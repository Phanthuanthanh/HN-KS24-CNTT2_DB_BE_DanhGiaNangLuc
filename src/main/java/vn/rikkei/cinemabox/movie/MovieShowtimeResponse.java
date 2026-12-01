package vn.rikkei.cinemabox.movie;

import com.fasterxml.jackson.annotation.JsonFormat;
import java.time.LocalDateTime;
import vn.rikkei.cinemabox.showtime.Showtime;

/** DTO suất chiếu của một phim. */
public record MovieShowtimeResponse(
        Long id,
        String roomName,
        @JsonFormat(pattern = "yyyy-MM-dd'T'HH:mm:ss")
        LocalDateTime startTime,
        Long price,
        Integer availableSeats) {

    public static MovieShowtimeResponse from(Showtime s) {
        return new MovieShowtimeResponse(
                s.getId(),
                s.getRoom().getName(),
                s.getStartTime(),
                s.getPrice(),
                s.getAvailableSeats());
    }
}
