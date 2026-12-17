package handbook.booking;

public record PairBooking(Seats seats) {
    public int book() {
        return seats.reserve(2);
    }
}
