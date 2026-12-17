package handbook.booking;

public class Inventory implements Seats {
    private int available = 4;

    @Override
    public synchronized int reserve(int count) {
        if (count <= 0) throw new IllegalArgumentException("invalid count");
        if (count > available) throw new IllegalStateException("sold out");
        available -= count;
        return available;
    }

    @Override
    public int reservePair() {
        return reserve(2);
    }

    @Override
    public synchronized int remaining() {
        return available;
    }
}
