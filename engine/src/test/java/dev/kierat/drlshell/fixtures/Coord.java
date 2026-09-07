package dev.kierat.drlshell.fixtures;

/** A static-factory fact, as Immutables and many hand-written value classes expose. */
public final class Coord {

    private final int x;
    private final int y;

    private Coord(int x, int y) {
        this.x = x;
        this.y = y;
    }

    public static Coord of(int x, int y) {
        return new Coord(x, y);
    }

    public int getX() {
        return x;
    }

    public int getY() {
        return y;
    }

    @Override
    public String toString() {
        return "Coord[" + x + ", " + y + "]";
    }
}
