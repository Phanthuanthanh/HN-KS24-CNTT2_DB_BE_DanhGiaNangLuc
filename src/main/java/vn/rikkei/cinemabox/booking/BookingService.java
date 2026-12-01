package vn.rikkei.cinemabox.booking;

import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.locks.ReentrantLock;
import org.springframework.stereotype.Service;
import vn.rikkei.cinemabox.common.ResourceNotFoundException;

/**
 * Điều phối đặt vé và huỷ vé: giữ khoá theo từng showtimeId bên ngoài transaction
 * để tuần tự hoá các request cùng suất chiếu trước khi vào DB transaction.
 */
@Service
public class BookingService {

    private final BookingTxService bookingTxService;
    private final BookingRepository bookingRepository;
    private final ConcurrentHashMap<Long, ReentrantLock> showtimeLocks = new ConcurrentHashMap<>();

    public BookingService(BookingTxService bookingTxService, BookingRepository bookingRepository) {
        this.bookingTxService = bookingTxService;
        this.bookingRepository = bookingRepository;
    }

    public BookingResponse createBooking(CreateBookingRequest req) {
        ReentrantLock lock = showtimeLocks.computeIfAbsent(req.showtimeId(), id -> new ReentrantLock(true));
        lock.lock();
        try {
            return bookingTxService.createBookingInTx(req);
        } finally {
            lock.unlock();
        }
    }

    public BookingResponse cancelBooking(Long bookingId) {
        Long showtimeId = bookingRepository.findShowtimeIdById(bookingId)
                .orElseThrow(() -> new ResourceNotFoundException("Không tìm thấy vé id=" + bookingId));
        ReentrantLock lock = showtimeLocks.computeIfAbsent(showtimeId, id -> new ReentrantLock(true));
        lock.lock();
        try {
            return bookingTxService.cancelBookingInTx(bookingId);
        } finally {
            lock.unlock();
        }
    }
}

