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

import javafx.application.Application;
import org.game.eternity2.model.Hint;
import javafx.application.Platform;
import javafx.geometry.Insets;
import javafx.scene.Scene;
import javafx.scene.control.*;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.GridPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.VBox;
import javafx.stage.Stage;

/**
 * JavaFX UI for Eternity server with statistics panel.
 *
 * @author Silvere Martin-Michiellot
 * @version 2.0
  * @author Antigravity
  * @since 1.0
 */
public class ServerApp extends Application {

    private EternityServer server;
    private TextArea logArea;
    private Label statusLabel;
    private Label clientCountLabel;
    private Label jobsLabel;
    private Label packetsLabel;
    private Label solvingTimeLabel;
    private Label bestScoreLabel;
    private Button startBtn;
    private Button stopBtn;
    private GridPane boardDisplay;
    private ScrollPane boardScroll;
    private javafx.scene.chart.LineChart<Number, Number> throughputChart;
    private javafx.scene.chart.XYChart.Series<Number, Number> throughputSeries;
    private javafx.scene.chart.LineChart<Number, Number> clientCountChart;
    private javafx.scene.chart.XYChart.Series<Number, Number> clientCountSeries;
    private long startTimeMillis;
    private long lastTickTimeMillis = 0;
    private Label connectedTimeLabel;
    private Label cumulativeTimeLabel;
    private double zoomFactor = 1.0;

    private Button browseBtn;
    private Label selectedFileLabel;
    private java.io.File selectedPuzzleFile;
    private org.game.eternity2.model.UnifiedPuzzle currentPuzzle;
    private java.util.concurrent.ScheduledExecutorService uiUpdaterScheduler;

    public void start(Stage primaryStage) {
        primaryStage.setTitle("Eternity Server - Distributed Solver");
        try {
            java.io.InputStream iconStream = getClass().getResourceAsStream("/images/server_icon.png");
            if (iconStream != null) {
                primaryStage.getIcons().add(new javafx.scene.image.Image(iconStream));
            }
        } catch (Exception e) {}
        server = new EternityServer(EternityServer.DEFAULT_PORT);

        // Menu
        MenuBar menuBar = new MenuBar();
        Menu toolsMenu = new Menu("Tools");
        MenuItem designerItem = new MenuItem("Puzzle Designer");
        designerItem.setOnAction(e -> new PuzzleDesigner().show());
        toolsMenu.getItems().add(designerItem);
        menuBar.getMenus().add(toolsMenu);

        // Controls
        startBtn = new Button("Start Server");
        stopBtn = new Button("Stop Server");
        stopBtn.setDisable(true);

        HBox controls = new HBox(10, startBtn, stopBtn);
        controls.setPadding(new Insets(5));

        // Status bar
        statusLabel = new Label("● Stopped");
        statusLabel.setStyle("-fx-text-fill: red; -fx-font-weight: bold;");
        clientCountLabel = new Label("Clients: 0");
        HBox statusBar = new HBox(20, statusLabel, clientCountLabel);
        statusBar.setPadding(new Insets(5));

        // Configuration Panel
        // Configuration Panel
        Label configTitle = new Label("Configuration");
        configTitle.setStyle("-fx-font-weight: bold;");
        ComboBox<String> puzzleCombo = new ComboBox<>();
        
        // Dynamic scanning of resources
        java.io.File puzzlesDir = new java.io.File("src/main/resources/puzzles/");
        refreshPuzzleList(puzzleCombo, puzzlesDir);
        
        puzzleCombo.getItems().add("Custom (.json)");
        puzzleCombo.getSelectionModel().select(0);

        browseBtn = new Button("Browse...");
        browseBtn.setDisable(true);
        selectedFileLabel = new Label("Selected: " + puzzleCombo.getValue());



        Button saveBestBtn = new Button("Save Best Solution");
        saveBestBtn.setStyle("-fx-base: #e8f5e9;");
        saveBestBtn.setOnAction(e -> {
            if (server == null || !server.isRunning()) {
                new Alert(Alert.AlertType.WARNING, "Server is not running.").show();
                return;
            }
            org.game.eternity2.model.BoardPrimitive best = server.getMasterBoard();
            if (best == null || best.getPlacedCount() == 0) {
                new Alert(Alert.AlertType.WARNING, "No solution found yet to save.").show();
                return;
            }
            javafx.stage.FileChooser fileChooser = new javafx.stage.FileChooser();
            fileChooser.setTitle("Save Current Best Solution");
            fileChooser.setInitialFileName("puzzle_" + puzzleCombo.getValue() + "_best.json");
            java.io.File file = fileChooser.showSaveDialog(primaryStage);
            if (file != null) {
                try {
                    org.game.eternity2.io.PuzzleLoaderWriter.saveUnifiedSolution(file.toPath(), currentPuzzle, best, 22);
                    new Alert(Alert.AlertType.INFORMATION, "Best solution saved to " + file.getName()).show();
                } catch (Exception ex) {
                    new Alert(Alert.AlertType.ERROR, "Save failed: " + ex.getMessage()).show();
                }
            }
        });

        puzzleCombo.setOnAction(e -> {
            if (server != null && server.isRunning()) {
                server.stopServer();
                updateStatus(false);
            }
            boolean isCustom = "Custom (.json)".equals(puzzleCombo.getValue());
            browseBtn.setDisable(!isCustom);
            selectedFileLabel.setText(isCustom ? "No file selected" : "Selected: " + puzzleCombo.getValue());
            renderInitialEmptyBoard(puzzleCombo.getValue());
        });

        browseBtn.setOnAction(e -> {
            javafx.stage.FileChooser fileChooser = new javafx.stage.FileChooser();
            fileChooser.setInitialDirectory(new java.io.File("."));
            selectedPuzzleFile = fileChooser.showOpenDialog(primaryStage);
            if (selectedPuzzleFile != null) {
                selectedFileLabel.setText(selectedPuzzleFile.getName());
                renderInitialEmptyBoard("Custom (.json)");
            }
        });

        VBox configPanel = new VBox(8, configTitle, 
            new HBox(10, puzzleCombo, browseBtn, selectedFileLabel),
            new HBox(10, saveBestBtn));
        configPanel.setPadding(new Insets(10));
        configPanel.setStyle("-fx-background-color: #fff3e0; -fx-border-color: #ff9800;");

        // Statistics panel
        Label statsTitle = new Label("Server Statistics");
        statsTitle.setStyle("-fx-font-weight: bold;");
        jobsLabel = new Label("Jobs: 0/0");
        packetsLabel = new Label("Packets: 0/0");
        bestScoreLabel = new Label("Best Score: 0/0 (0.0%)");
        connectedTimeLabel = new Label("⏱ Temps connecté (≥1 client) : 00:00:00");
        cumulativeTimeLabel = new Label("⚡ Temps cumulé clients        : 00:00:00");

        VBox statsPanel = new VBox(8, statsTitle, jobsLabel, packetsLabel, bestScoreLabel, connectedTimeLabel, cumulativeTimeLabel);
        statsPanel.setPadding(new Insets(10));
        statsPanel.setStyle("-fx-background-color: #e8f4f8; -fx-border-color: #4a90e2;");

        // Charts
        javafx.scene.chart.NumberAxis xClient = new javafx.scene.chart.NumberAxis();
        xClient.setLabel("Time (s)");
        javafx.scene.chart.NumberAxis yClient = new javafx.scene.chart.NumberAxis();
        yClient.setLabel("Clients");

        clientCountChart = new javafx.scene.chart.LineChart<>(xClient, yClient);
        clientCountChart.setTitle("Connected Clients");
        clientCountChart.setCreateSymbols(false);
        clientCountChart.setPrefHeight(180);

        clientCountSeries = new javafx.scene.chart.XYChart.Series<>();
        clientCountSeries.setName("Clients");
        clientCountChart.getData().add(clientCountSeries);

        javafx.scene.chart.NumberAxis xPerf = new javafx.scene.chart.NumberAxis();
        xPerf.setLabel("Time (s)");
        javafx.scene.chart.NumberAxis yPerf = new javafx.scene.chart.NumberAxis();
        yPerf.setLabel("Throughput (PPS)");

        throughputChart = new javafx.scene.chart.LineChart<>(xPerf, yPerf);
        throughputChart.setTitle("System Performance");
        throughputChart.setCreateSymbols(false);
        throughputChart.setPrefHeight(180);

        throughputSeries = new javafx.scene.chart.XYChart.Series<>();
        throughputSeries.setName("Throughput (PPS)");
        throughputChart.getData().add(throughputSeries);

        // Start Server Action
        startBtn.setOnAction(e -> {
            throughputSeries.getData().clear();
            clientCountSeries.getData().clear();
            startTimeMillis = System.currentTimeMillis();
            lastTickTimeMillis = System.currentTimeMillis();
            String selectedPuzzle = puzzleCombo.getValue();
            
            try {
                org.game.eternity2.model.UnifiedPuzzle up;
                if ("Custom (.json)".equals(selectedPuzzle)) {
                    if (selectedPuzzleFile == null) return;
                    try {
                        currentPuzzle = org.game.eternity2.io.PuzzleLoaderWriter.loadUnified(selectedPuzzleFile.toPath());
                    } catch (Exception ex) {
                        long[] pieces = org.game.eternity2.io.PuzzleLoaderWriter.loadPieces(selectedPuzzleFile.toPath());
                        currentPuzzle = new org.game.eternity2.model.UnifiedPuzzle();
                        currentPuzzle.pieces = new java.util.ArrayList<>();
                        for (long p : pieces) {
                            currentPuzzle.pieces.add(new org.game.eternity2.model.UnifiedPuzzle.PieceData(
                                org.game.eternity2.model.PiecePrimitive.getId(p),
                                org.game.eternity2.model.PiecePrimitive.getTop(p),
                                org.game.eternity2.model.PiecePrimitive.getRight(p),
                                org.game.eternity2.model.PiecePrimitive.getBottom(p),
                                org.game.eternity2.model.PiecePrimitive.getLeft(p)
                            ));
                        }
                        if (pieces.length == 16) { currentPuzzle.width = 4; currentPuzzle.height = 4; }
                        else if (pieces.length == 256) { currentPuzzle.width = 16; currentPuzzle.height = 16; }
                    }
                } else {
                    currentPuzzle = org.game.eternity2.io.PuzzleLoaderWriter.loadSmart(selectedPuzzle);
                }

                long[] pieces = org.game.eternity2.io.PuzzleLoaderWriter.toPrimitives(currentPuzzle);
                java.util.List<org.game.eternity2.model.Hint> hints = new java.util.ArrayList<>();
                if (currentPuzzle.hints != null) {
                    for (org.game.eternity2.model.UnifiedPuzzle.HintData hd : currentPuzzle.hints) {
                        hints.add(new org.game.eternity2.model.Hint(hd.x, hd.y, hd.pieceId, hd.rotation));
                    }
                }

                server.initializeGame(currentPuzzle.width, currentPuzzle.height, "Scanline", hints, pieces);
                server.getStatistics().resetTimers();
                server.startServer();
                updateStatus(true);
            } catch (Exception ex) { 
                ex.printStackTrace(); 
                javafx.application.Platform.runLater(() -> logArea.appendText("Error loading puzzle: " + ex.getMessage() + "\n"));
            }
        });

        stopBtn.setOnAction(e -> {
            server.stopServer();
            updateStatus(false);
        });

        // Log area
        logArea = new TextArea();
        logArea.setEditable(false);
        logArea.setPrefHeight(200);
        logArea.setStyle("-fx-font-family: 'Consolas'; -fx-font-size: 11px;");

        // Board Display
        boardDisplay = new GridPane();
        boardDisplay.setStyle("-fx-background-color: #eeeeee;");
        javafx.scene.Group boardGroup = new javafx.scene.Group(boardDisplay);
        boardScroll = new ScrollPane(boardGroup);
        boardScroll.setFitToWidth(true);
        boardScroll.setFitToHeight(true);
        boardScroll.setStyle("-fx-background: #eeeeee;");
        
        boardScroll.setOnScroll(e -> {
            if (e.isControlDown()) {
                double delta = e.getDeltaY();
                if (delta > 0) zoomFactor *= 1.1;
                else zoomFactor /= 1.1;
                boardGroup.setScaleX(zoomFactor);
                boardGroup.setScaleY(zoomFactor);
                e.consume();
            }
        });

        VBox rightPanel = new VBox(10, new Label("Best Solution Found"), boardScroll);
        VBox.setVgrow(boardScroll, javafx.scene.layout.Priority.ALWAYS);

        // Layout
        VBox leftPanel = new VBox(10, configPanel, statsPanel, clientCountChart, throughputChart, logArea);
        HBox mainContent = new HBox(10, leftPanel, rightPanel);
        HBox.setHgrow(leftPanel, javafx.scene.layout.Priority.ALWAYS);
        HBox.setHgrow(rightPanel, javafx.scene.layout.Priority.ALWAYS);

        BorderPane root = new BorderPane();
        root.setTop(menuBar);
        root.setCenter(mainContent);
        root.setBottom(new VBox(controls, statusBar));

        primaryStage.setScene(new Scene(root, 1100, 850));
        primaryStage.show();
        renderInitialEmptyBoard(puzzleCombo.getValue());

        server.setGui(new ServerUI() {
            @Override
            public void log(String msg) {
                Platform.runLater(() -> {
                    logArea.appendText(msg + "\n");
                    logArea.setScrollTop(Double.MAX_VALUE);
                });
            }
            @Override
            public void setServerStatus(boolean running) { Platform.runLater(() -> updateStatus(running)); }
            @Override
            public void updateClientCount(int count) { Platform.runLater(() -> clientCountLabel.setText("Clients: " + count)); }
            @Override
            public void updateBestBoard(org.game.eternity2.model.BoardPrimitive board) {
                Platform.runLater(() -> {
                    org.game.eternity2.util.BoardRenderer.renderBoard(boardDisplay, board, 600, 600);
                    bestScoreLabel.setText("Best Score: " + org.game.eternity2.util.BoardRenderer.formatScore(board.computeScore(), board.getWidth(), board.getHeight()));
                });
            }
            @Override
            public void updateThroughput(double totalPps) {
                Platform.runLater(() -> {
                    if (server != null && server.isRunning()) {
                        double timeSec = (System.currentTimeMillis() - startTimeMillis) / 1000.0;
                        throughputSeries.getData().add(new javafx.scene.chart.XYChart.Data<>(timeSec, totalPps));
                        if (throughputSeries.getData().size() > 100) throughputSeries.getData().remove(0);
                    }
                });
            }
        });

        startUIUpdater();
    }

    private void startUIUpdater() {
        uiUpdaterScheduler = java.util.concurrent.Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r);
            t.setDaemon(true);
            return t;
        });

        uiUpdaterScheduler.scheduleAtFixedRate(() -> {
            if (server != null && server.isRunning()) {
                long now = System.currentTimeMillis();
                long delta = now - lastTickTimeMillis;
                lastTickTimeMillis = now;

                server.getStatistics().tickTime(delta);

                Platform.runLater(() -> {
                    ServerStatistics stats = server.getStatistics();
                    JobManager.JobStatistics jobStats = server.getJobManager().getStatistics();
                    jobsLabel.setText(String.format("Jobs: %d/%d (%.1f%%)", jobStats.completed(), jobStats.total(), jobStats.getCompletionPercentage()));
                    packetsLabel.setText(String.format("Data Packets: %d sent, %d received | Stat Packets: %d sent, %d received", 
                            stats.getDataPacketsSent(), stats.getDataPacketsReceived(), 
                            stats.getStatPacketsSent(), stats.getStatPacketsReceived()));

                    connectedTimeLabel.setText("\u23F1 Temps connecté (\u22651 client) : " + formatDuration(stats.getConnectedTimeMs()));
                    cumulativeTimeLabel.setText("\u26A1 Temps cumulé clients        : " + formatDuration(stats.getCumulativeClientTimeMs()));
                    
                    double timeSec = (System.currentTimeMillis() - startTimeMillis) / 1000.0;
                    clientCountSeries.getData().add(new javafx.scene.chart.XYChart.Data<>(timeSec, stats.getConnectedClients()));
                    if (clientCountSeries.getData().size() > 100) clientCountSeries.getData().remove(0);
                });
            } else {
                lastTickTimeMillis = System.currentTimeMillis();
            }
        }, 0, 1000, java.util.concurrent.TimeUnit.MILLISECONDS);
    }

    private void updateStatus(boolean running) {
        statusLabel.setText(running ? "● Running" : "● Stopped");
        statusLabel.setStyle("-fx-text-fill: " + (running ? "green" : "red") + "; -fx-font-weight: bold;");
        startBtn.setDisable(running);
        stopBtn.setDisable(!running);
    }

    public static void main(String[] args) {
        System.setProperty("appType", "server");
        launch(args);
    }

    private void refreshPuzzleList(ComboBox<String> combo, java.io.File dir) {
        combo.getItems().clear();
        if (dir.exists()) {
            java.io.File[] files = dir.listFiles((d, name) -> name.endsWith(".json"));
            if (files != null) {
                for (java.io.File f : files) {
                    String name = f.getName().replace(".json", "");
                    if (!combo.getItems().contains(name)) combo.getItems().add(name);
                }
            }
            java.io.File[] legacy = dir.listFiles((d, name) -> name.endsWith(".puzzle"));
            if (legacy != null) {
                for (java.io.File f : legacy) {
                    String name = f.getName().replace(".puzzle", "");
                    if (!combo.getItems().contains(name)) combo.getItems().add(name);
                }
            }
        }
        if (combo.getItems().isEmpty()) {
            combo.getItems().addAll(
                    "puzzle_16x16_empty_board",
                    "puzzle_4x4_empty_board",
                    "puzzle_6x6_empty_board",
                    "puzzle_12x6_empty_board");
        }
    }

    private void renderInitialEmptyBoard(String selectedPuzzle) {
        try {
            int w = 16, h = 16;
            if ("Custom (.json)".equals(selectedPuzzle)) {
                if (selectedPuzzleFile != null) {
                    try {
                        org.game.eternity2.model.UnifiedPuzzle up = org.game.eternity2.io.PuzzleLoaderWriter.loadUnified(selectedPuzzleFile.toPath());
                        w = up.width; h = up.height;
                    } catch (Exception ex) {
                        long[] pieces = org.game.eternity2.io.PuzzleLoaderWriter.loadPieces(selectedPuzzleFile.toPath());
                        if (pieces.length == 16) { w = 4; h = 4; }
                        else if (pieces.length == 256) { w = 16; h = 16; }
                    }
                } else {
                    return;
                }
            } else {
                org.game.eternity2.model.UnifiedPuzzle up = org.game.eternity2.io.PuzzleLoaderWriter.loadSmart(selectedPuzzle);
                w = up.width; h = up.height;
            }
            final int finalW = w; final int finalH = h;
            Platform.runLater(() -> {
                org.game.eternity2.util.BoardRenderer.renderBoard(boardDisplay, new org.game.eternity2.model.BoardPrimitive(finalW, finalH), 600, 600);
                bestScoreLabel.setText("Best Score: " + org.game.eternity2.util.BoardRenderer.formatScore(0, finalW, finalH));
            });
        } catch (Exception ignored) {}
    }

    /** Converts a millisecond duration to the HH:mm:ss display string. */
    private static String formatDuration(long ms) {
        long s = (ms / 1000) % 60;
        long m = (ms / (1000 * 60)) % 60;
        long h = ms / (1000 * 60 * 60);
        return String.format("%02d:%02d:%02d", h, m, s);
    }

    @Override
    public void stop() throws Exception {
        if (uiUpdaterScheduler != null) {
            uiUpdaterScheduler.shutdownNow();
            uiUpdaterScheduler = null;
        }
        if (server != null && server.isRunning()) {
            server.stopServer();
        }
        super.stop();
    }
}

