package org.game.eternity2;

import org.game.eternity2.io.FlatBuffersSerializer;
import org.game.eternity2.io.PuzzleLoaderWriter;
import org.game.eternity2.model.BoardPrimitive;
import org.game.eternity2.model.PiecePrimitive;
import org.game.eternity2.server.security.JwtProvider;
import org.game.eternity2.solver.EternitySolverEngine;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Regression & security unit tests covering audit fixes.
 */
class SecurityAndRegressionAuditTest {

    @Test
    @DisplayName("FlatBuffersSerializer preserves piece rotation on round-trip")
    void testFlatBuffersPreservesRotation() {
        BoardPrimitive board = new BoardPrimitive(2, 2);
        long p = PiecePrimitive.create(1, 0, 5, 10, 0);
        p = PiecePrimitive.rotateCW(p);
        p = PiecePrimitive.rotateCW(p);
        assertEquals(2, PiecePrimitive.getRotation(p));

        board.placePiece(0, 0, p);
        byte[] bytes = FlatBuffersSerializer.serialize(board);
        BoardPrimitive restored = FlatBuffersSerializer.deserialize(bytes);

        assertEquals(2, PiecePrimitive.getRotation(restored.getPiece(0, 0)));
        assertEquals(1, PiecePrimitive.getId(restored.getPiece(0, 0)));
    }

    @Test
    @DisplayName("FlatBuffersSerializer rejects empty payload")
    void testFlatBuffersRejectsEmptyPayload() {
        assertThrows(IllegalArgumentException.class, () -> FlatBuffersSerializer.deserialize(new byte[0]));
        assertThrows(IllegalArgumentException.class, () -> FlatBuffersSerializer.deserialize(null));
    }

    @Test
    @DisplayName("PuzzleLoaderWriter rejects path traversal attempts")
    void testPuzzleLoaderRejectsPathTraversal() {
        assertThrows(IllegalArgumentException.class, () -> PuzzleLoaderWriter.loadSmart("../../etc/passwd"));
        assertThrows(IllegalArgumentException.class, () -> PuzzleLoaderWriter.loadSmart("..\\..\\Windows\\win.ini"));
        assertThrows(IllegalArgumentException.class, () -> PuzzleLoaderWriter.loadFromSeparateFiles("../secret"));
    }

    @Test
    @DisplayName("BoardPrimitive.placePiece enforces bounds checking")
    void testBoardPlacePieceBoundsCheck() {
        BoardPrimitive board = new BoardPrimitive(4, 4);
        long p = PiecePrimitive.create(1, 0, 1, 2, 0);
        assertThrows(IndexOutOfBoundsException.class, () -> board.placePiece(4, 0, p));
        assertThrows(IndexOutOfBoundsException.class, () -> board.placePiece(-1, 0, p));
        assertThrows(IndexOutOfBoundsException.class, () -> board.placePiece(0, 4, p));
    }

    @Test
    @DisplayName("EternitySolverEngine resets state across jobs and handles trailing fixed hints")
    void testSolverEngineStateResetAndTrailingHints() {
        // Simple solvable 2x2 puzzle:
        // (0,0): T=0, R=1, B=2, L=0 (id 1)
        // (1,0): T=0, R=0, B=3, L=1 (id 2)
        // (0,1): T=2, R=4, B=0, L=0 (id 3)
        // (1,1): T=3, R=0, B=0, L=4 (id 4)
        long p1 = PiecePrimitive.create(1, 0, 1, 2, 0);
        long p2 = PiecePrimitive.create(2, 0, 0, 3, 1);
        long p3 = PiecePrimitive.create(3, 2, 4, 0, 0);
        long p4 = PiecePrimitive.create(4, 3, 0, 0, 4);
        long[] allPieces = new long[] { p1, p2, p3, p4 };

        EternitySolverEngine engine = new EternitySolverEngine(allPieces, 2, 2);

        // Job 1: full solve from empty board
        BoardPrimitive empty = new BoardPrimitive(2, 2);
        engine.loadState(empty);
        engine.solve();
        assertTrue(engine.getBestBoard().isComplete(), "Job 1 should solve 2x2 puzzle");

        // Job 2: reuse same engine with fixed hints at (1,0), (0,1), (1,1) and empty cell at (0,0)
        // Previously failed because pieceUsed was not reset AND cursor+1 <= bestPlacedCount
        BoardPrimitive withTrailingHints = new BoardPrimitive(2, 2);
        withTrailingHints.placePiece(1, 0, p2);
        withTrailingHints.placePiece(0, 1, p3);
        withTrailingHints.placePiece(1, 1, p4);

        engine.loadState(withTrailingHints);
        engine.solve();
        BoardPrimitive solved2 = engine.getBestBoard();
        assertTrue(solved2.isComplete(), "Job 2 should solve with trailing fixed hints");
        assertEquals(1, PiecePrimitive.getId(solved2.getPiece(0, 0)));
    }

    @Test
    @DisplayName("JwtProvider handles non-numeric subject gracefully")
    void testJwtProviderNonNumericSubject() {
        JwtProvider provider = new JwtProvider("0123456789abcdef0123456789abcdef", 1);
        assertNull(provider.getUserId("not-a-valid-jwt"));
    }
}
