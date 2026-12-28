package com.simpleeconomy.games;

import com.simpleeconomy.games.FourBoard.Cell;
import com.simpleeconomy.games.FourBoard.Piece;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class FourBoardTest {

    /** Rows from the top; no four in a row anywhere, also not after swapping the colours. */
    private static final List<String> DRAWN = List.of(
            "RRGGRRG",
            "GGRRGGR",
            "RRGGRRG",
            "GGRRGGR",
            "RRGGRRG",
            "GGRRGGR");

    @Test
    void everyLineWinsForBothColours() {
        Set<Set<Cell>> lines = lines();
        assertEquals(69, lines.size());
        for (Piece piece : Piece.values()) {
            for (Set<Cell> line : lines) {
                for (Cell finishing : lastPieces(line)) {
                    FourBoard board = boardWithout(line, finishing, piece);
                    assertEquals(Optional.empty(), board.winner(), () -> "Won before the last piece of " + line);
                    assertEquals(Optional.of(finishing), board.drop(piece, finishing.column()));
                    assertEquals(Optional.of(piece), board.winner(), () -> "No win for " + line);
                    assertTrue(board.winningCells().containsAll(line));
                }
            }
        }
    }

    @Test
    void piecesStackFromTheBottomUntilTheColumnIsFull() {
        FourBoard board = new FourBoard();
        for (int i = 0; i < FourBoard.ROWS; i++) {
            Piece piece = i % 2 == 0 ? Piece.RED : Piece.GOLD;
            Cell expected = new Cell(3, FourBoard.ROWS - 1 - i);
            assertEquals(OptionalInt.of(expected.row()), board.landingRow(3));
            assertEquals(Optional.of(expected), board.drop(piece, 3));
            assertEquals(Optional.of(expected), board.last());
            assertEquals(Optional.of(piece), board.at(3, expected.row()));
        }
        assertEquals(OptionalInt.empty(), board.landingRow(3));
        assertEquals(Optional.empty(), board.drop(Piece.RED, 3));
        assertEquals(Optional.of(new Cell(3, 0)), board.last());
    }

    @Test
    void fiveInARowHighlightsAllFive() {
        FourBoard board = new FourBoard();
        for (int column : new int[] {0, 1, 3, 4, 2}) {
            board.drop(Piece.RED, column);
        }
        assertEquals(row(5, 0, 5), board.winningCells());
    }

    @Test
    void sevenInARowHighlightsAllSeven() {
        FourBoard board = new FourBoard();
        for (int column : new int[] {0, 1, 2, 4, 5, 6, 3}) {
            board.drop(Piece.GOLD, column);
        }
        assertEquals(row(5, 0, 7), board.winningCells());
    }

    @Test
    void onePieceCanFinishTwoLines() {
        FourBoard board = new FourBoard();
        for (int i = 0; i < 3; i++) {
            board.drop(Piece.RED, 0);
        }
        board.drop(Piece.GOLD, 1);
        board.drop(Piece.GOLD, 1);
        board.drop(Piece.RED, 1);
        board.drop(Piece.GOLD, 2);
        board.drop(Piece.GOLD, 2);
        board.drop(Piece.GOLD, 3);
        board.drop(Piece.GOLD, 2);
        board.drop(Piece.RED, 2);
        board.drop(Piece.GOLD, 3);
        board.drop(Piece.GOLD, 3);
        board.drop(Piece.RED, 1);
        board.drop(Piece.RED, 3);
        assertEquals(Optional.empty(), board.winner());

        board.drop(Piece.RED, 0);

        Set<Cell> both = new HashSet<>(row(2, 0, 4));
        for (int r = 2; r < 6; r++) {
            both.add(new Cell(0, r));
        }
        assertEquals(both, board.winningCells());
    }

    @Test
    void linesDoNotWrapAroundTheEdge() {
        FourBoard board = new FourBoard();
        for (int column : new int[] {5, 6}) {
            board.drop(Piece.GOLD, column);
            board.drop(Piece.RED, column);
        }
        for (int column : new int[] {0, 1}) {
            board.drop(Piece.RED, column);
        }
        assertEquals(Optional.empty(), board.winner());
        assertTrue(board.winningCells().isEmpty());
    }

    @Test
    void aWonBoardTakesNoMorePieces() {
        FourBoard board = new FourBoard();
        for (int column = 0; column < 4; column++) {
            board.drop(Piece.RED, column);
        }
        assertEquals(Optional.empty(), board.drop(Piece.GOLD, 6));
        assertEquals(Optional.of(Piece.RED), board.winner());
        assertEquals(Optional.of(new Cell(3, 5)), board.last());
    }

    @Test
    void aFullBoardWithoutALineHasNoWinner() {
        FourBoard board = new FourBoard();
        for (int r = FourBoard.ROWS - 1; r >= 0; r--) {
            for (int column = 0; column < FourBoard.COLUMNS; column++) {
                assertFalse(board.full());
                board.drop(DRAWN.get(r).charAt(column) == 'R' ? Piece.RED : Piece.GOLD, column);
            }
        }
        assertTrue(board.full());
        assertEquals(Optional.empty(), board.winner());
    }

    private static Set<Cell> row(int row, int from, int to) {
        Set<Cell> cells = new HashSet<>();
        for (int column = from; column < to; column++) {
            cells.add(new Cell(column, row));
        }
        return cells;
    }

    private static Set<Set<Cell>> lines() {
        Set<Set<Cell>> lines = new HashSet<>();
        for (int column = 0; column < 7; column++) {
            for (int row = 0; row < 6; row++) {
                if (column <= 3) {
                    lines.add(Set.of(new Cell(column, row), new Cell(column + 1, row), new Cell(column + 2, row), new Cell(column + 3, row)));
                }
                if (row <= 2) {
                    lines.add(Set.of(new Cell(column, row), new Cell(column, row + 1), new Cell(column, row + 2), new Cell(column, row + 3)));
                }
                if (column <= 3 && row <= 2) {
                    lines.add(Set.of(new Cell(column, row), new Cell(column + 1, row + 1), new Cell(column + 2, row + 2), new Cell(column + 3, row + 3)));
                }
                if (column <= 3 && row >= 3) {
                    lines.add(Set.of(new Cell(column, row), new Cell(column + 1, row - 1), new Cell(column + 2, row - 2), new Cell(column + 3, row - 3)));
                }
            }
        }
        return lines;
    }

    private static List<Cell> lastPieces(Set<Cell> line) {
        List<Cell> sorted = new ArrayList<>(line);
        sorted.sort(Comparator.comparingInt(Cell::row));
        boolean vertical = sorted.stream().map(Cell::column).distinct().count() == 1;
        return vertical ? sorted.subList(0, 1) : Collections.unmodifiableList(sorted);
    }

    /** One of the two fillings never touches the line with its own colour in a way that wins early. */
    private static FourBoard boardWithout(Set<Cell> line, Cell finishing, Piece piece) {
        FourBoard board = boardWithout(line, finishing, piece, 0);
        return board.winner().isEmpty() ? board : boardWithout(line, finishing, piece, 1);
    }

    private static FourBoard boardWithout(Set<Cell> line, Cell finishing, Piece piece, int phase) {
        FourBoard board = new FourBoard();
        for (int row = FourBoard.ROWS - 1; row >= 0; row--) {
            for (int column = 0; column < FourBoard.COLUMNS; column++) {
                Cell cell = new Cell(column, row);
                int height = row;
                boolean needed = !cell.equals(finishing)
                        && line.stream().anyMatch(other -> other.column() == cell.column() && other.row() <= height);
                boolean above = finishing.column() == column && row <= finishing.row();
                if (needed && !above) {
                    board.drop(line.contains(cell) ? piece : filler(cell, piece, phase), column);
                }
            }
        }
        return board;
    }

    /** Pairs of columns that alternate per row, so the pieces below a line rarely make one themselves. */
    private static Piece filler(Cell cell, Piece piece, int phase) {
        return (cell.column() / 2 + cell.row() + phase) % 2 == 0 ? piece.other() : piece;
    }
}
