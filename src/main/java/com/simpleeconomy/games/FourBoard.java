package com.simpleeconomy.games;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.Set;
import java.util.stream.IntStream;

/** Columns count from the left and rows from the top, both from zero. */
public final class FourBoard {

    public static final int COLUMNS = 7;
    public static final int ROWS = 6;
    private static final int IN_A_ROW = 4;
    private static final int[][] DIRECTIONS = {{1, 0}, {0, 1}, {1, 1}, {1, -1}};
    private static final List<List<Cell>> LINES = lines();

    public enum Piece {
        RED, GOLD;

        public Piece other() {
            return this == RED ? GOLD : RED;
        }

        /** One-based, as saved: the starter is seat 1. */
        public int seat() {
            return ordinal() + 1;
        }

        public static Piece ofSeat(int seat) {
            return switch (seat) {
                case 1 -> RED;
                case 2 -> GOLD;
                default -> throw new IllegalArgumentException("No such seat: " + seat);
            };
        }
    }

    public record Cell(int column, int row) {}

    private final Piece[][] cells = new Piece[COLUMNS][ROWS];
    private int pieces;
    private Cell last;
    private Set<Cell> winning = Set.of();

    public Optional<Piece> at(int column, int row) {
        return Optional.ofNullable(cells[column][row]);
    }

    /** The row where a piece would land, or empty when the column is full. */
    public OptionalInt landingRow(int column) {
        return IntStream.iterate(ROWS - 1, row -> row >= 0, row -> row - 1)
                .filter(row -> cells[column][row] == null).findFirst();
    }

    /** Empty when the column is full or the game is already won. */
    public Optional<Cell> drop(Piece piece, int column) {
        Objects.requireNonNull(piece, "piece");
        OptionalInt row = landingRow(column);
        if (row.isEmpty() || !winning.isEmpty()) {
            return Optional.empty();
        }
        last = new Cell(column, row.getAsInt());
        cells[column][last.row()] = piece;
        pieces++;
        winning = linesOf(piece);
        return Optional.of(last);
    }

    public Optional<Cell> last() {
        return Optional.ofNullable(last);
    }

    /** The cells of every winning line, empty while nobody has won. */
    public Set<Cell> winningCells() {
        return winning;
    }

    public Optional<Piece> winner() {
        return winning.isEmpty() ? Optional.empty() : at(last.column(), last.row());
    }

    public boolean full() {
        return pieces == COLUMNS * ROWS;
    }

    private Set<Cell> linesOf(Piece piece) {
        Set<Cell> found = new HashSet<>();
        for (List<Cell> line : LINES) {
            if (line.stream().allMatch(cell -> cells[cell.column()][cell.row()] == piece)) {
                found.addAll(line);
            }
        }
        return Set.copyOf(found);
    }

    private static List<List<Cell>> lines() {
        List<List<Cell>> lines = new ArrayList<>();
        for (int[] step : DIRECTIONS) {
            for (int column = 0; column < COLUMNS; column++) {
                for (int row = 0; row < ROWS; row++) {
                    int endColumn = column + step[0] * (IN_A_ROW - 1);
                    int endRow = row + step[1] * (IN_A_ROW - 1);
                    if (endColumn < COLUMNS && endRow >= 0 && endRow < ROWS) {
                        lines.add(line(column, row, step));
                    }
                }
            }
        }
        return List.copyOf(lines);
    }

    private static List<Cell> line(int column, int row, int[] step) {
        return IntStream.range(0, IN_A_ROW)
                .mapToObj(i -> new Cell(column + i * step[0], row + i * step[1])).toList();
    }
}
