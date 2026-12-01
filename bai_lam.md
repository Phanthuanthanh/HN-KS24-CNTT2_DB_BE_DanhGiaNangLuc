# Bài làm CinemaBox – Database + Backend

Họ tên: Phan Thuận Thành
Mã sinh viên:
Lớp: K24-CNTT2

## Pha 1 (không dùng AI)

Tự đánh dấu phần đã xong trước mốc 1 (chỉ để GV tham khảo, không thay cho kết quả chấm):

- [x] I1  - [x] I2  - [x] I3  - [x] Endpoint GET /api/movies/{id}/showtimes
- [x] F1  - [x] F2  - [x] F3  - [x] API khách hàng (tạo, xem, danh sách, validate, lỗi)

Ghi chú (nếu có):

## Pha 2 (được dùng AI)

### Cách bạn chống bán vượt số ghế khi nhiều người đặt cùng lúc

Kết hợp hai lớp bảo vệ theo từng suất chiếu (`showtimeId`): bên ngoài transaction, `BookingService` dùng `ReentrantLock` công bằng (`fair = true`) theo từng `showtimeId` (`ConcurrentHashMap<Long, ReentrantLock>`) để tuần tự hoá các request cùng suất mà không giữ kết nối DB trong lúc chờ và không ảnh hưởng các suất khác; bên trong transaction (`BookingTxService`), truy vấn `ShowtimeRepository.findByIdForUpdate` dùng khoá bi quan `PESSIMISTIC_WRITE` (`SELECT ... FOR UPDATE`) đọc và trừ ghế trực tiếp trên bản ghi đã khoá, đồng thời `schema.sql` có ràng buộc `CHECK (available_seats >= 0)`. Chọn cách này vì khi có nhiều luồng đồng thời kèm các request thanh toán lỗi, khoá tuần tự tránh từ chối nhầm request hợp lệ (không như optimistic lock không retry) và giữ trọn vẹn `available_seats >= 0`. Đã kiểm chứng bằng hai test đa luồng trong `BookingApiTest` (`datVeDongThoi_nhieuLuongCungLuc_banDungSoGheKhongVuotKhongTuChoiNham` và `datVeDongThoi_lanThanhToanLoi_duLieuVaMaTraVeDung`).

### Cách bạn hoàn tác khi thanh toán lỗi

Trong `BookingTxService.createBookingInTx`, phương thức được gắn `@Transactional`: sau khi kiểm tra đủ ghế và tính `totalAmount`, hệ thống trừ `available_seats` của `Showtime` và gọi `saveAndFlush`, rồi mới gọi `PaymentGateway.charge(customerId, totalAmount)`. Nếu cổng thanh toán từ chối và ném `PaymentFailedException` (một `RuntimeException`), Spring tự động rollback toàn bộ transaction (khôi phục `available_seats`, không tạo dòng `bookings` nào), sau đó `GlobalExceptionHandler` bắt `PaymentFailedException` và trả HTTP `402` với mã lỗi `PAYMENT_FAILED`.

### Test bạn đã viết (tên lớp, tên test, mỗi test kiểm tra điều gì)

Lớp `BookingApiTest` (`src/test/java/vn/rikkei/cinemabox/BookingApiTest.java`, dùng `@SpringBootTest(webEnvironment = RANDOM_PORT)` và `TestRestTemplate`):
1. `datVeThanhCong_standardVaGoldGiam5PhanTramLamTronXuong`: kiểm tra đặt vé `201`, khách `STANDARD` giữ nguyên giá, khách `GOLD` giảm 5% làm tròn xuống tới đồng (`105 * 95 / 100 = 99`), trừ đúng `available_seats`.
2. `datVeSaiDauVao_khongTimThay_vaKhongDuGhe`: kiểm tra `400 VALIDATION_FAILED` (kèm `details`), `400 BAD_REQUEST` khi JSON sai kiểu, `404 NOT_FOUND` khi khách/suất không tồn tại, `409 NOT_ENOUGH_SEATS` khi thiếu ghế và dữ liệu không đổi.
3. `thanhToanBiTuChoi_tra402VaHoanTacDuLieu`: kiểm tra giao dịch vượt 1.000.000đ trả `402 PAYMENT_FAILED`, hoàn tác `available_seats` và không lưu vé.
4. `huyVeConfirmed_traGheVaChuyenCancelled_huyLanHaiTra409`: kiểm tra `POST /api/bookings/{id}/cancel` trả `200`, chuyển `CANCELLED`, trả lại ghế; huỷ lần 2 trả `409 INVALID_STATE`; vé không tồn tại trả `404 NOT_FOUND`.
5. `rangBuocDb_khongChoPhepAvailableSeatsAm`: kiểm tra `schema.sql` (`CHECK (available_seats >= 0)`) chặn trực tiếp cập nhật âm ở tầng CSDL.
6. `datVeDongThoi_nhieuLuongCungLuc_banDungSoGheKhongVuotKhongTuChoiNham`: kiểm tra 20 luồng đồng thời đặt vào suất có 10 ghế -> đúng 5 vé `201` (10 ghế), 15 request `409`, `available_seats = 0`.
7. `datVeDongThoi_lanThanhToanLoi_duLieuVaMaTraVeDung`: kiểm tra 16 luồng đồng thời lẫn request hợp lệ (500.000đ) và request vượt hạn mức (1.250.000đ) -> mã trả về đúng (`201`, `402`, `409`), bán hết đúng 10 ghế cho các request hợp lệ, dữ liệu nhất quán.

### Nhật ký dùng AI

| # | Bạn hỏi AI điều gì | AI gợi ý gì | Bạn giữ / sửa / bỏ, vì sao |
|---|---|---|---|
| 1 | Cách thiết kế API đặt vé `POST /api/bookings` và xử lý lỗi khi thanh toán thất bại ở Pha 2 | Tạo DTO `CreateBookingRequest`/`BookingResponse`, thêm `NotEnoughSeatsException` (`409 NOT_ENOUGH_SEATS`), bắt `PaymentFailedException` (`402 PAYMENT_FAILED`), giảm 5% cho `GOLD` và bọc logic trong `@Transactional` để tự rollback khi `PaymentGateway.charge` lỗi | Giữ cấu trúc DTO và mapping lỗi theo bảng `ApiError` của đề; sửa phép tính giảm 5% sang tính số nguyên `(baseAmount * 95L) / 100L` thay vì số thực để tránh sai số làm tròn, kiểm chứng bằng test `datVeThanhCong_standardVaGoldGiam5PhanTramLamTronXuong` và `thanhToanBiTuChoi_tra402VaHoanTacDuLieu` |
| 2 | Cách chống bán vượt số ghế khi nhiều luồng đặt vé cùng lúc mà không bị từ chối nhầm hoặc nghẽn `LOCK_TIMEOUT` | Gợi ý kết hợp khoá `ReentrantLock` theo từng `showtimeId` ở `BookingService` (bên ngoài transaction) và `LockModeType.PESSIMISTIC_WRITE` ở `BookingTxService` (bên trong `@Transactional`), kèm `CHECK (available_seats >= 0)` trong `schema.sql` | Giữ giải pháp tách `BookingService` và `BookingTxService` vì thử kiểm chứng thấy nếu khoá bên trong `@Transactional` sẽ đọc dữ liệu trước khi luồng trước commit, còn tách ra đảm bảo mỗi luồng chỉ vào DB sau khi luồng trước commit/rollback xong; kiểm chứng bằng 2 test đa luồng (`datVeDongThoi_...`) và test ràng buộc DB chạy xanh |
| 3 | Cách bổ sung phần nâng cao huỷ vé `POST /api/bookings/{id}/cancel` an toàn đồng thời và viết bộ test JUnit 5 cho Pha 2 | Gợi ý thêm `InvalidStateException` (`409 INVALID_STATE`), khoá cả `Booking` và `Showtime` khi huỷ, và viết `BookingApiTest` dùng `TestRestTemplate` + `CountDownLatch` | Giữ và bổ sung thêm bước lấy `showtimeId` để dùng chung khoá `showtimeLocks` giữa đặt vé và huỷ vé cùng suất, tránh xung đột khi đặt và huỷ diễn ra song song; đã chạy `./gradlew.bat test` kiểm chứng toàn bộ test xanh |
