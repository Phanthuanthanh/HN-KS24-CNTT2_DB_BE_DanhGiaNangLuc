package vn.rikkei.cinemabox.booking;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import vn.rikkei.cinemabox.common.InvalidStateException;
import vn.rikkei.cinemabox.common.NotEnoughSeatsException;
import vn.rikkei.cinemabox.common.ResourceNotFoundException;
import vn.rikkei.cinemabox.customer.Customer;
import vn.rikkei.cinemabox.customer.CustomerRepository;
import vn.rikkei.cinemabox.payment.PaymentGateway;
import vn.rikkei.cinemabox.showtime.Showtime;
import vn.rikkei.cinemabox.showtime.ShowtimeRepository;

/**
 * Thực thi nghiệp vụ đặt vé và huỷ vé bên trong một database transaction.
 * Khi PaymentGateway ném PaymentFailedException, toàn bộ thay đổi ghế sẽ được tự động rollback.
 */
@Service
public class BookingTxService {

    private final BookingRepository bookingRepository;
    private final CustomerRepository customerRepository;
    private final ShowtimeRepository showtimeRepository;
    private final PaymentGateway paymentGateway;

    public BookingTxService(
            BookingRepository bookingRepository,
            CustomerRepository customerRepository,
            ShowtimeRepository showtimeRepository,
            PaymentGateway paymentGateway) {
        this.bookingRepository = bookingRepository;
        this.customerRepository = customerRepository;
        this.showtimeRepository = showtimeRepository;
        this.paymentGateway = paymentGateway;
    }

    @Transactional
    public BookingResponse createBookingInTx(CreateBookingRequest req) {
        Customer customer = customerRepository.findById(req.customerId())
                .orElseThrow(() -> new ResourceNotFoundException("Không tìm thấy khách hàng id=" + req.customerId()));

        Showtime showtime = showtimeRepository.findByIdForUpdate(req.showtimeId())
                .orElseThrow(() -> new ResourceNotFoundException("Không tìm thấy suất chiếu id=" + req.showtimeId()));

        if (showtime.getAvailableSeats() < req.quantity()) {
            throw new NotEnoughSeatsException(
                    "Suất chiếu không đủ ghế (còn " + showtime.getAvailableSeats() + ", yêu cầu " + req.quantity() + ")");
        }

        long baseAmount = showtime.getPrice() * req.quantity();
        long totalAmount = "GOLD".equals(customer.getMemberLevel())
                ? (baseAmount * 95L) / 100L
                : baseAmount;

        // Trừ ghế và flush trước khi gọi cổng thanh toán để ràng buộc DB và cơ chế rollback hoạt động thực sự.
        showtime.setAvailableSeats(showtime.getAvailableSeats() - req.quantity());
        showtimeRepository.saveAndFlush(showtime);

        String paymentRef = paymentGateway.charge(customer.getId(), totalAmount);

        Booking booking = new Booking();
        booking.setCustomer(customer);
        booking.setShowtime(showtime);
        booking.setQuantity(req.quantity());
        booking.setTotalAmount(totalAmount);
        booking.setStatus("CONFIRMED");
        booking.setPaymentRef(paymentRef);

        Booking saved = bookingRepository.saveAndFlush(booking);
        return BookingResponse.from(saved);
    }

    @Transactional
    public BookingResponse cancelBookingInTx(Long bookingId) {
        Booking booking = bookingRepository.findByIdForUpdate(bookingId)
                .orElseThrow(() -> new ResourceNotFoundException("Không tìm thấy vé id=" + bookingId));

        if (!"CONFIRMED".equals(booking.getStatus())) {
            throw new InvalidStateException(
                    "Chỉ có thể huỷ vé ở trạng thái CONFIRMED, trạng thái hiện tại: " + booking.getStatus());
        }

        Showtime showtime = showtimeRepository.findByIdForUpdate(booking.getShowtime().getId())
                .orElseThrow(() -> new ResourceNotFoundException("Không tìm thấy suất chiếu id=" + booking.getShowtime().getId()));

        showtime.setAvailableSeats(showtime.getAvailableSeats() + booking.getQuantity());
        showtimeRepository.saveAndFlush(showtime);

        booking.setStatus("CANCELLED");
        Booking saved = bookingRepository.saveAndFlush(booking);
        return BookingResponse.from(saved);
    }
}

