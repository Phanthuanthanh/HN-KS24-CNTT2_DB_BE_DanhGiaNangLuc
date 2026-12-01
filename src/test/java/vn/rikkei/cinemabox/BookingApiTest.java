package vn.rikkei.cinemabox;

import static org.junit.jupiter.api.Assertions.*;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import vn.rikkei.cinemabox.booking.Booking;
import vn.rikkei.cinemabox.booking.BookingRepository;
import vn.rikkei.cinemabox.booking.BookingResponse;
import vn.rikkei.cinemabox.booking.CreateBookingRequest;
import vn.rikkei.cinemabox.common.ApiError;
import vn.rikkei.cinemabox.movie.Movie;
import vn.rikkei.cinemabox.movie.MovieRepository;
import vn.rikkei.cinemabox.showtime.Room;
import vn.rikkei.cinemabox.showtime.RoomRepository;
import vn.rikkei.cinemabox.showtime.Showtime;
import vn.rikkei.cinemabox.showtime.ShowtimeRepository;

/** Kiểm thử API đặt vé, hoàn tác khi thanh toán lỗi, huỷ vé, ràng buộc DB và đặt vé đồng thời. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class BookingApiTest {

    @Autowired
    private TestRestTemplate rest;

    @Autowired
    private ShowtimeRepository showtimeRepository;

    @Autowired
    private BookingRepository bookingRepository;

    @Autowired
    private MovieRepository movieRepository;

    @Autowired
    private RoomRepository roomRepository;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    private Showtime taoSuatChieuTest(long price, int availableSeats) {
        Movie movie = movieRepository.findById(1L).orElseThrow();
        Room room = roomRepository.findById(1L).orElseThrow();
        Showtime s = new Showtime();
        s.setMovie(movie);
        s.setRoom(room);
        s.setStartTime(LocalDateTime.of(2026, 12, 20, 19, 0));
        s.setPrice(price);
        s.setAvailableSeats(availableSeats);
        return showtimeRepository.saveAndFlush(s);
    }

    @Test
    void datVeThanhCong_standardVaGoldGiam5PhanTramLamTronXuong() {
        Showtime st = taoSuatChieuTest(105L, 10);

        // Khách STANDARD (id=2): 105 * 2 = 210
        ResponseEntity<BookingResponse> resStd = rest.postForEntity(
                "/api/bookings", new CreateBookingRequest(2L, st.getId(), 2), BookingResponse.class);
        assertEquals(HttpStatus.CREATED, resStd.getStatusCode());
        assertNotNull(resStd.getBody());
        assertEquals(210L, resStd.getBody().totalAmount());
        assertEquals("CONFIRMED", resStd.getBody().status());
        assertNotNull(resStd.getBody().paymentRef());
        assertTrue(resStd.getBody().paymentRef().startsWith("PAY-"));

        // Khách GOLD (id=1): 105 * 1 * 95 / 100 = 99 (làm tròn xuống từ 99.75)
        ResponseEntity<BookingResponse> resGold = rest.postForEntity(
                "/api/bookings", new CreateBookingRequest(1L, st.getId(), 1), BookingResponse.class);
        assertEquals(HttpStatus.CREATED, resGold.getStatusCode());
        assertNotNull(resGold.getBody());
        assertEquals(99L, resGold.getBody().totalAmount());

        Showtime updated = showtimeRepository.findById(st.getId()).orElseThrow();
        assertEquals(7, updated.getAvailableSeats());
    }

    @Test
    void datVeSaiDauVao_khongTimThay_vaKhongDuGhe() {
        Showtime st = taoSuatChieuTest(80_000L, 3);

        // quantity ngoài 1..5 và thiếu trường -> 400 VALIDATION_FAILED
        ResponseEntity<ApiError> badQty = rest.postForEntity(
                "/api/bookings", new CreateBookingRequest(2L, st.getId(), 6), ApiError.class);
        assertEquals(HttpStatus.BAD_REQUEST, badQty.getStatusCode());
        assertEquals("VALIDATION_FAILED", badQty.getBody().error());
        assertTrue(badQty.getBody().details().stream().anyMatch(d -> d.field().equals("quantity")));

        // JSON sai kiểu -> 400 BAD_REQUEST
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        ResponseEntity<ApiError> badJson = rest.postForEntity(
                "/api/bookings", new HttpEntity<>("{\"customerId\":2,\"showtimeId\":1,\"quantity\":\"abc\"}", headers), ApiError.class);
        assertEquals(HttpStatus.BAD_REQUEST, badJson.getStatusCode());
        assertEquals("BAD_REQUEST", badJson.getBody().error());

        // Không tìm thấy khách hàng -> 404 NOT_FOUND
        ResponseEntity<ApiError> notFound = rest.postForEntity(
                "/api/bookings", new CreateBookingRequest(99999L, st.getId(), 1), ApiError.class);
        assertEquals(HttpStatus.NOT_FOUND, notFound.getStatusCode());
        assertEquals("NOT_FOUND", notFound.getBody().error());

        // Không đủ ghế (còn 3, đặt 4) -> 409 NOT_ENOUGH_SEATS
        ResponseEntity<ApiError> notEnough = rest.postForEntity(
                "/api/bookings", new CreateBookingRequest(2L, st.getId(), 4), ApiError.class);
        assertEquals(HttpStatus.CONFLICT, notEnough.getStatusCode());
        assertEquals("NOT_ENOUGH_SEATS", notEnough.getBody().error());

        assertEquals(3, showtimeRepository.findById(st.getId()).orElseThrow().getAvailableSeats());
    }

    @Test
    void thanhToanBiTuChoi_tra402VaHoanTacDuLieu() {
        Showtime st = taoSuatChieuTest(250_000L, 12);
        long soVeTruoc = bookingRepository.count();

        // 5 * 250.000 = 1.250.000 > 1.000.000 -> FakePaymentGateway từ chối
        ResponseEntity<ApiError> res = rest.postForEntity(
                "/api/bookings", new CreateBookingRequest(2L, st.getId(), 5), ApiError.class);

        assertEquals(HttpStatus.PAYMENT_REQUIRED, res.getStatusCode());
        assertNotNull(res.getBody());
        assertEquals(402, res.getBody().status());
        assertEquals("PAYMENT_FAILED", res.getBody().error());

        // Số ghế phải được hoàn tác nguyên vẹn về 12 và không sinh thêm booking nào
        Showtime after = showtimeRepository.findById(st.getId()).orElseThrow();
        assertEquals(12, after.getAvailableSeats());
        assertEquals(soVeTruoc, bookingRepository.count());
    }

    @Test
    void huyVeConfirmed_traGheVaChuyenCancelled_huyLanHaiTra409() {
        Showtime st = taoSuatChieuTest(100_000L, 10);

        ResponseEntity<BookingResponse> created = rest.postForEntity(
                "/api/bookings", new CreateBookingRequest(2L, st.getId(), 3), BookingResponse.class);
        assertEquals(HttpStatus.CREATED, created.getStatusCode());
        Long bookingId = created.getBody().id();
        assertEquals(7, showtimeRepository.findById(st.getId()).orElseThrow().getAvailableSeats());

        // Huỷ lần 1 -> 200 CANCELLED, ghế trả về 10
        ResponseEntity<BookingResponse> cancelled = rest.postForEntity(
                "/api/bookings/" + bookingId + "/cancel", null, BookingResponse.class);
        assertEquals(HttpStatus.OK, cancelled.getStatusCode());
        assertNotNull(cancelled.getBody());
        assertEquals("CANCELLED", cancelled.getBody().status());
        assertEquals(10, showtimeRepository.findById(st.getId()).orElseThrow().getAvailableSeats());

        // Huỷ lần 2 -> 409 INVALID_STATE
        ResponseEntity<ApiError> secondCancel = rest.postForEntity(
                "/api/bookings/" + bookingId + "/cancel", null, ApiError.class);
        assertEquals(HttpStatus.CONFLICT, secondCancel.getStatusCode());
        assertEquals("INVALID_STATE", secondCancel.getBody().error());

        // Huỷ vé không tồn tại -> 404 NOT_FOUND
        ResponseEntity<ApiError> missing = rest.postForEntity(
                "/api/bookings/999999/cancel", null, ApiError.class);
        assertEquals(HttpStatus.NOT_FOUND, missing.getStatusCode());
        assertEquals("NOT_FOUND", missing.getBody().error());
    }

    @Test
    void rangBuocDb_khongChoPhepAvailableSeatsAm() {
        Showtime st = taoSuatChieuTest(50_000L, 5);
        assertThrows(DataIntegrityViolationException.class, () ->
                jdbcTemplate.update("UPDATE showtimes SET available_seats = -1 WHERE id = ?", st.getId()));
    }

    @Test
    void datVeDongThoi_nhieuLuongCungLuc_banDungSoGheKhongVuotKhongTuChoiNham() throws Exception {
        int initialSeats = 10;
        Showtime st = taoSuatChieuTest(100_000L, initialSeats);

        int threads = 20;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch ready = new CountDownLatch(threads);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<ResponseEntity<String>>> futures = new ArrayList<>();

        for (int i = 0; i < threads; i++) {
            Callable<ResponseEntity<String>> task = () -> {
                ready.countDown();
                start.await();
                return rest.postForEntity(
                        "/api/bookings", new CreateBookingRequest(2L, st.getId(), 2), String.class);
            };
            futures.add(pool.submit(task));
        }

        assertTrue(ready.await(5, TimeUnit.SECONDS));
        start.countDown();

        int ok201 = 0;
        int notEnough409 = 0;
        for (Future<ResponseEntity<String>> f : futures) {
            ResponseEntity<String> r = f.get(15, TimeUnit.SECONDS);
            if (r.getStatusCode() == HttpStatus.CREATED) {
                ok201++;
            } else if (r.getStatusCode() == HttpStatus.CONFLICT) {
                notEnough409++;
            } else {
                fail("Trạng thái bất ngờ: " + r.getStatusCode() + " - " + r.getBody());
            }
        }
        pool.shutdown();

        assertEquals(5, ok201);
        assertEquals(15, notEnough409);

        Showtime after = showtimeRepository.findById(st.getId()).orElseThrow();
        assertEquals(0, after.getAvailableSeats());

        List<Booking> confirmed = bookingRepository.findAll().stream()
                .filter(b -> b.getShowtime().getId().equals(st.getId()) && "CONFIRMED".equals(b.getStatus()))
                .toList();
        int totalBooked = confirmed.stream().mapToInt(Booking::getQuantity).sum();
        assertEquals(initialSeats, after.getAvailableSeats() + totalBooked);
        assertTrue(confirmed.stream().allMatch(b -> b.getPaymentRef() != null && !b.getPaymentRef().isBlank()));
    }

    @Test
    void datVeDongThoi_lanThanhToanLoi_duLieuVaMaTraVeDung() throws Exception {
        int initialSeats = 10;
        // price = 250.000:
        // - quantity=2 -> 500.000 (<= 1.000.000, thanh toán thành công)
        // - quantity=5 -> 1.250.000 (> 1.000.000, cổng thanh toán từ chối 402 PAYMENT_FAILED)
        Showtime st = taoSuatChieuTest(250_000L, initialSeats);

        int threads = 16;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch ready = new CountDownLatch(threads);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<ResponseEntity<String>>> futures = new ArrayList<>();

        for (int i = 0; i < threads; i++) {
            int qty = (i % 2 == 0) ? 5 : 2;
            Callable<ResponseEntity<String>> task = () -> {
                ready.countDown();
                start.await();
                return rest.postForEntity(
                        "/api/bookings", new CreateBookingRequest(2L, st.getId(), qty), String.class);
            };
            futures.add(pool.submit(task));
        }

        assertTrue(ready.await(5, TimeUnit.SECONDS));
        start.countDown();

        int ok201 = 0;
        int payment402 = 0;
        int notEnough409 = 0;
        for (Future<ResponseEntity<String>> f : futures) {
            ResponseEntity<String> r = f.get(15, TimeUnit.SECONDS);
            if (r.getStatusCode() == HttpStatus.CREATED) {
                ok201++;
            } else if (r.getStatusCode() == HttpStatus.PAYMENT_REQUIRED) {
                payment402++;
            } else if (r.getStatusCode() == HttpStatus.CONFLICT) {
                notEnough409++;
            } else {
                fail("Trạng thái bất ngờ: " + r.getStatusCode() + " - " + r.getBody());
            }
        }
        pool.shutdown();

        // 8 luồng hợp lệ (qty=2) phải bán trọn 10 ghế -> đúng 5 vé thành công (10 ghế)
        assertEquals(5, ok201);
        assertTrue(payment402 + notEnough409 == 11);

        Showtime after = showtimeRepository.findById(st.getId()).orElseThrow();
        assertEquals(0, after.getAvailableSeats());

        List<Booking> confirmed = bookingRepository.findAll().stream()
                .filter(b -> b.getShowtime().getId().equals(st.getId()) && "CONFIRMED".equals(b.getStatus()))
                .toList();
        int totalBooked = confirmed.stream().mapToInt(Booking::getQuantity).sum();
        assertEquals(initialSeats, after.getAvailableSeats() + totalBooked);
        assertTrue(confirmed.stream().allMatch(b -> b.getPaymentRef() != null && !b.getPaymentRef().isBlank()));
    }
}

