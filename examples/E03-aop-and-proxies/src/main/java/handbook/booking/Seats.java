package handbook.booking;

public interface Seats {
    int reserve(int count);
    int reservePair();
    int remaining();
}
