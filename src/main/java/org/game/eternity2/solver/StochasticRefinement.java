package org.game.eternity2.solver;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.game.eternity2.model.BoardPrimitive;
import org.game.eternity2.model.PiecePrimitive;
import java.util.Arrays;
import java.util.Random;

/**
 * Stochastic refinement engine using local search (Hill Climbing).
 * Optimized for finding high-score configurations by swapping pieces.
 */
public class StochasticRefinement {
    private static final Logger logger = LogManager.getLogger(StochasticRefinement.class);

    private final int width;
    private final int height;
    private final Random random;
    private long[] board;
    private boolean[] isFixed;
    private volatile boolean stopRequested = false;
    private org.game.eternity2.client.ClientStatistics statistics;

    public StochasticRefinement(int width, int height) {
        this.width = width;
        this.height = height;
        this.random = new Random();
        this.board = new long[width * height];
        this.isFixed = new boolean[width * height];
    }

    public StochasticRefinement(int width, int height, long seed) {
        this.width = width;
        this.height = height;
        this.random = new Random(seed);
        this.board = new long[width * height];
        this.isFixed = new boolean[width * height];
    }

    public void stop() {
        this.stopRequested = true;
    }

    public void resetStop() {
        this.stopRequested = false;
    }

    public void setSeed(long seed) {
        this.random.setSeed(seed);
    }

    public void setStatistics(org.game.eternity2.client.ClientStatistics stats) {
        this.statistics = stats;
    }

    public void initializeRandom(long[] allPieces) {
        // Shuffle pieces and fill board
        long[] shuffled = allPieces.clone();
        for (int i = shuffled.length - 1; i > 0; i--) {
            int j = random.nextInt(i + 1);
            long temp = shuffled[i];
            shuffled[i] = shuffled[j];
            shuffled[j] = temp;
        }
        System.arraycopy(shuffled, 0, board, 0, Math.min(shuffled.length, board.length));
    }

    public void initializeFromBoard(BoardPrimitive initialBoard, long[] allPieces) {
        Arrays.fill(isFixed, false);
        stopRequested = false;

        int maxId = 256;
        if (allPieces != null) {
            for (long p : allPieces) {
                maxId = Math.max(maxId, PiecePrimitive.getId(p));
            }
        }
        boolean[] used = new boolean[maxId + 100];

        for (int i = 0; i < board.length; i++) {
            long piece = initialBoard.getPiece(i % width, i / width);
            board[i] = piece;
            if (piece != 0) {
                isFixed[i] = true;
                int id = PiecePrimitive.getId(piece);
                if (id < used.length) {
                    used[id] = true;
                }
            }
        }

        // Fill remaining empty slots with unused pieces from allPieces
        if (allPieces != null) {
            long[] remaining = new long[allPieces.length];
            int remCount = 0;
            for (long p : allPieces) {
                int id = PiecePrimitive.getId(p);
                if (id >= used.length || !used[id]) {
                    remaining[remCount++] = p;
                }
            }
            for (int i = remCount - 1; i > 0; i--) {
                int j = random.nextInt(i + 1);
                long tmp = remaining[i];
                remaining[i] = remaining[j];
                remaining[j] = tmp;
            }
            int remIdx = 0;
            for (int i = 0; i < board.length && remIdx < remCount; i++) {
                if (board[i] == 0) {
                    board[i] = remaining[remIdx++];
                }
            }
        }
    }

    public BoardPrimitive getBestBoard() {
        BoardPrimitive res = new BoardPrimitive(width, height);
        for (int i = 0; i < board.length; i++) {
            res.placePiece(i % width, i / width, board[i]);
        }
        return res;
    }

    /**
     * Perform local search to minimize mismatches.
     */
    public void refine(int maxIterations) {
        int currentMismatches = countMismatches();
        if (currentMismatches == 0) {
            return;
        }

        for (int i = 0; i < maxIterations; i++) {
            if ((i & 4095) == 0 && (stopRequested || Thread.currentThread().isInterrupted())) {
                break;
            }
            if (statistics != null && i > 0 && i % 10000 == 0) {
                statistics.addBacktracks(10000);
                statistics.incrementPiecesPlaced(10000);
            }

            // 50% swap two pieces, 50% rotate one piece
            if (random.nextBoolean()) {
                int p1 = random.nextInt(board.length);
                int p2 = random.nextInt(board.length);
                if (p1 == p2 || isFixed[p1] || isFixed[p2]) {
                    continue;
                }

                long t1 = board[p1];
                long t2 = board[p2];

                board[p1] = t2;
                board[p2] = t1;

                int newMismatches = countMismatches();
                if (newMismatches < currentMismatches) {
                    currentMismatches = newMismatches;
                    if (statistics != null) statistics.updateBestBoard(getBestBoard());
                    if (i % 1000 == 0) {
                        logger.debug("Iteration {}, Mismatches: {}", i, currentMismatches);
                    }
                    if (currentMismatches == 0) break;
                } else {
                    board[p1] = t1;
                    board[p2] = t2;
                }
            } else {
                int p = random.nextInt(board.length);
                if (isFixed[p]) {
                    continue;
                }
                long orig = board[p];
                if (orig != 0) {
                    long rotated = PiecePrimitive.rotateCW(orig);
                    board[p] = rotated;
                    int newMismatches = countMismatches();
                    if (newMismatches < currentMismatches) {
                        currentMismatches = newMismatches;
                        if (statistics != null) statistics.updateBestBoard(getBestBoard());
                        if (i % 1000 == 0) {
                            logger.debug("Iteration {}, Mismatches: {}", i, currentMismatches);
                        }
                        if (currentMismatches == 0) break;
                    } else {
                        board[p] = orig;
                    }
                }
            }
        }
    }

    private int countMismatches() {
        int mismatches = 0;
        for (int y = 0; y < height; y++) {
            for (int x = 0; x < width; x++) {
                long p = board[y * width + x];
                if (p == 0) continue;

                // Check Top
                if (y > 0) {
                    int pTop = PiecePrimitive.getTop(p);
                    if (pTop == 0) {
                        mismatches++; // Interior border edge mismatch
                    } else {
                        long top = board[(y - 1) * width + x];
                        if (top != 0 && PiecePrimitive.getBottom(top) != pTop) mismatches++;
                    }
                } else if (PiecePrimitive.getTop(p) != 0) {
                    mismatches++; // Top border mismatch
                }

                // Check Left
                if (x > 0) {
                    int pLeft = PiecePrimitive.getLeft(p);
                    if (pLeft == 0) {
                        mismatches++; // Interior border edge mismatch
                    } else {
                        long left = board[y * width + (x - 1)];
                        if (left != 0 && PiecePrimitive.getRight(left) != pLeft) mismatches++;
                    }
                } else if (PiecePrimitive.getLeft(p) != 0) {
                    mismatches++; // Left border mismatch
                }

                // Check Bottom border
                if (y == height - 1 && PiecePrimitive.getBottom(p) != 0) {
                    mismatches++;
                }

                // Check Right border
                if (x == width - 1 && PiecePrimitive.getRight(p) != 0) {
                    mismatches++;
                }
            }
        }
        return mismatches;
    }

    public long[] getBoard() { return board; }
}
