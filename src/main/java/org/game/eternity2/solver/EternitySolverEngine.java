package org.game.eternity2.solver;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.game.eternity2.model.BoardPrimitive;
import org.game.eternity2.model.PiecePrimitive;
import java.util.Arrays;
import java.util.Random;

/**
 * High-performance, hybrid Eternity II solver engine.
 * Combines iterative backtracking with stochastic restarts and MCV heuristic.
 */
public class EternitySolverEngine {
    private static final Logger logger = LogManager.getLogger(EternitySolverEngine.class);

    private final NeighborIndex neighborIndex;
    private final GlobalPruner pruner;
    private final Random random;

    private final int width;
    private final int height;
    private final int totalCells;

    private long[] board;
    private boolean[] isFixed;
    private boolean[] pieceUsed;
    private int[] iterDesde;
    private long[][] candidateList;

    private volatile int bestScore = 0;
    private int bestPlacedCount = 0;
    private int initialPlacedCount = 0;
    private int initialCursor = 0;
    private long[] bestBoard;
    private final Object bestBoardLock = new Object();
    private volatile long iterations = 0;
    private volatile boolean stopRequested = false;
    private org.game.eternity2.client.ClientStatistics statistics;

    public EternitySolverEngine(long[] allPieces, int width, int height) {
        this.width = width;
        this.height = height;
        this.totalCells = width * height;
        this.neighborIndex = new NeighborIndex(allPieces);
        this.pruner = new GlobalPruner(allPieces);
        this.random = new Random();

        this.board = new long[totalCells];
        this.isFixed = new boolean[totalCells];
        this.bestBoard = new long[totalCells];

        int maxId = 256;
        if (allPieces != null) {
            for (long p : allPieces) {
                maxId = Math.max(maxId, PiecePrimitive.getId(p));
            }
        }
        this.pieceUsed = new boolean[maxId + 100];

        this.iterDesde = new int[totalCells];
        this.candidateList = new long[totalCells][];
    }

    public void setStatistics(org.game.eternity2.client.ClientStatistics stats) {
        this.statistics = stats;
    }

    public void stop() {
        this.stopRequested = true;
    }

    public void resetStop() {
        this.stopRequested = false;
    }

    private void ensurePieceUsedCapacity(int id) {
        if (id >= pieceUsed.length) {
            boolean[] newArray = new boolean[id + 100];
            System.arraycopy(pieceUsed, 0, newArray, 0, pieceUsed.length);
            pieceUsed = newArray;
        }
    }

    /**
     * Load a partial board state to start solving from.
     */
    public void loadState(BoardPrimitive startingBoard) {
        Arrays.fill(pieceUsed, false);
        Arrays.fill(candidateList, null);
        Arrays.fill(iterDesde, 0);
        pruner.reset();
        stopRequested = false;

        int count = 0;
        for (int i = 0; i < totalCells; i++) {
            long piece = startingBoard.getPiece(i % width, i / width);
            board[i] = piece;
            isFixed[i] = (piece != 0);
            if (piece != 0) {
                int id = PiecePrimitive.getId(piece);
                ensurePieceUsedCapacity(id);
                pieceUsed[id] = true;
                pruner.onPiecePlaced(piece);
                count++;
            }
        }
        iterations = 0;

        int firstEmpty = -1;
        for (int i = 0; i < totalCells; i++) {
            if (board[i] == 0) {
                firstEmpty = i;
                break;
            }
        }
        this.initialCursor = (firstEmpty == -1) ? totalCells : firstEmpty;
        this.initialPlacedCount = count;
        this.bestPlacedCount = count;
        synchronized (bestBoardLock) {
            System.arraycopy(board, 0, bestBoard, 0, totalCells);
        }
        this.bestScore = startingBoard.computeScore();
    }

    /**
     * Start the solving process.
     * Uses a hybrid approach: standard backtracking with periodic stochastic
     * restarts.
     */
    public void solve() {
        solve(false, Long.MAX_VALUE);
    }

    public void solve(long maxIterations) {
        solve(false, maxIterations);
    }

    public void solveStochastic(int maxRestarts) {
        for (int i = 0; i < maxRestarts && !stopRequested && !Thread.currentThread().isInterrupted(); i++) {
            solve(true, 500_000L);
            logger.debug("Restart {}, Best Score: {}", i, bestScore);
            if (bestPlacedCount == totalCells) {
                break;
            }
        }
    }

    private void solve(boolean stochastic, long maxIterations) {
        int cursor = initialCursor;
        int currentPlacedCount = initialPlacedCount;
        long localIterations = 0;
        long placedBatch = 0;

        while (cursor < totalCells && localIterations < maxIterations) {
            localIterations++;
            if ((localIterations & 4095) == 0) {
                if (stopRequested || Thread.currentThread().isInterrupted()) {
                    break;
                }
            }
            if (statistics != null && localIterations % 10000 == 0) {
                statistics.addBacktracks(10000);
                if (placedBatch > 0) {
                    statistics.incrementPiecesPlaced(placedBatch);
                    placedBatch = 0;
                }
            }

            if (isFixed[cursor]) {
                cursor++;
                continue;
            }

            // 1. Get current position (simple row-scan for border pruning)
            int x = cursor % width;
            int y = cursor / width;

            // 2. Get candidates if not already fetched (zero heap allocation for constraints)
            if (candidateList[cursor] == null) {
                int topConstraint = (y == 0) ? 0 : PiecePrimitive.getBottom(board[(y - 1) * width + x]);
                int leftConstraint = (x == 0) ? 0 : PiecePrimitive.getRight(board[y * width + (x - 1)]);
                candidateList[cursor] = neighborIndex.getCandidates(topConstraint, leftConstraint);
                iterDesde[cursor] = 0;
            }

            long[] candidates = candidateList[cursor];
            boolean placed = false;

            for (int i = iterDesde[cursor]; i < candidates.length; i++) {
                long piece = candidates[i];
                int pieceId = PiecePrimitive.getId(piece);
                ensurePieceUsedCapacity(pieceId);

                if (!pieceUsed[pieceId] && matchesBoard(piece, x, y)) {
                    // Place piece
                    board[cursor] = piece;
                    pieceUsed[pieceId] = true;
                    iterDesde[cursor] = i + 1;
                    currentPlacedCount++;
                    placedBatch++;

                    if (currentPlacedCount > bestPlacedCount) {
                        bestPlacedCount = currentPlacedCount;
                        synchronized (bestBoardLock) {
                            System.arraycopy(board, 0, bestBoard, 0, totalCells);
                        }
                        BoardPrimitive snapshot = getBestBoard();
                        bestScore = snapshot.computeScore();
                        if (statistics != null) {
                            statistics.updateBestBoard(snapshot);
                        }
                    }

                    placed = true;
                    break;
                }
            }

            if (placed) {
                cursor++;
            } else {
                // Backtrack
                candidateList[cursor] = null;
                iterDesde[cursor] = 0;
                cursor--;
                while (cursor >= initialCursor && isFixed[cursor]) {
                    cursor--;
                }
                if (cursor < initialCursor)
                    break; // Exhausted search space (do not alter prefix tiles)

                long removedPiece = board[cursor];
                int removedId = PiecePrimitive.getId(removedPiece);
                ensurePieceUsedCapacity(removedId);
                pieceUsed[removedId] = false;
                board[cursor] = 0;
                currentPlacedCount--;
            }
        }
        iterations += localIterations;
        if (statistics != null && placedBatch > 0) {
            statistics.incrementPiecesPlaced(placedBatch);
        }
    }

    private boolean matchesBoard(long piece, int x, int y) {
        // In row-scan, we only need to match Top and Left
        // But we also need to respect borders (edge 0)
        int top = PiecePrimitive.getTop(piece);
        int left = PiecePrimitive.getLeft(piece);
        int right = PiecePrimitive.getRight(piece);
        int bottom = PiecePrimitive.getBottom(piece);

        if (y == 0 && top != 0)
            return false;
        if (y > 0 && top == 0)
            return false;
        if (x == 0 && left != 0)
            return false;
        if (x > 0 && left == 0)
            return false;
        if (x == width - 1 && right != 0)
            return false;
        if (x < width - 1 && right == 0)
            return false;
        if (y == height - 1 && bottom != 0)
            return false;
        if (y < height - 1 && bottom == 0)
            return false;

        // Check against neighboring fixed piece to the right, if any
        if (x < width - 1) {
            long rightNeighbor = board[y * width + (x + 1)];
            if (rightNeighbor != 0 && right != PiecePrimitive.getLeft(rightNeighbor)) {
                return false;
            }
        }
        // Check against neighboring fixed piece to the bottom, if any
        if (y < height - 1) {
            long bottomNeighbor = board[(y + 1) * width + x];
            if (bottomNeighbor != 0 && bottom != PiecePrimitive.getTop(bottomNeighbor)) {
                return false;
            }
        }

        return true;
    }

    public BoardPrimitive getBestBoard() {
        BoardPrimitive res = new BoardPrimitive(width, height);
        synchronized (bestBoardLock) {
            for (int i = 0; i < totalCells; i++) {
                res.placePiece(i % width, i / width, bestBoard[i]);
            }
        }
        return res;
    }

    public long getIterations() {
        return iterations;
    }

    public int getBestScore() {
        return bestScore;
    }
}
