package vn.rikkei.cinemabox.showtime;

import java.util.List;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;

public interface ShowtimeRepository extends JpaRepository<Showtime, Long> {

    @EntityGraph(attributePaths = "room")
    List<Showtime> findByMovieIdOrderByStartTimeAsc(Long movieId);
}
