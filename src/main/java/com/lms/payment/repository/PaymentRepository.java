package com.lms.payment.repository;

import com.lms.payment.entity.Payment;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

/**
 * Repository cho {@link Payment}.
 *
 * <p>Giai doan 0 chi khai bao. Cac phuong thuc truy van duoc them dan o giai doan
 * dung den, kem {@code @EntityGraph} khi can nap quan he de tranh N+1.
 */
import com.lms.common.enums.PaymentStatus;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

@Repository
public interface PaymentRepository extends JpaRepository<Payment, Long> {

    /** Số đơn đã thanh toán (gồm cả đã hoàn) và số đơn đã hoàn theo khóa từ mốc {@code since}; chỉ các khóa có ≥ {@code minRefunded} đơn hoàn. */
    @Query(nativeQuery = true, value = "SELECT p.course_id, COUNT(*) AS total, SUM(CASE WHEN p.status = 'REFUNDED' THEN 1 ELSE 0 END) AS refunded "
            + "FROM payments p WHERE p.paid_at >= :since AND p.status IN ('PAID', 'REFUNDED') GROUP BY p.course_id "
            + "HAVING SUM(CASE WHEN p.status = 'REFUNDED' THEN 1 ELSE 0 END) >= :minRefunded")
    List<Object[]> refundRateByCourse(@org.springframework.data.repository.query.Param("since") java.time.LocalDateTime since,
                                      @org.springframework.data.repository.query.Param("minRefunded") int minRefunded);
    Optional<Payment> findByTxnRef(String txnRef);

    /**
     * Lịch sử giao dịch của chính người dùng (20/11/2026): lọc nhóm trạng thái, khoảng ngày tạo, tìm theo mã đơn/mã cổng/tên khóa; luôn phân trang.
     * {@code allStatuses = true} thì bỏ qua {@code statuses}.
     */
    @org.springframework.data.jpa.repository.EntityGraph(attributePaths = {"course", "coupon"})
    @Query("SELECT p FROM Payment p JOIN p.course c WHERE p.user.id = :userId AND (:allStatuses = true OR p.status IN :statuses) "
            + "AND (:from IS NULL OR p.createdAt >= :from) AND (:to IS NULL OR p.createdAt < :to) "
            + "AND (:q IS NULL OR LOWER(p.txnRef) LIKE :q OR LOWER(p.gatewayTxnNo) LIKE :q OR LOWER(c.title) LIKE :q) ORDER BY p.createdAt DESC")
    org.springframework.data.domain.Page<Payment> searchMine(@Param("userId") Long userId, @Param("allStatuses") boolean allStatuses,
                                                              @Param("statuses") java.util.Collection<PaymentStatus> statuses,
                                                              @Param("from") LocalDateTime from, @Param("to") LocalDateTime to,
                                                              @Param("q") String q, org.springframework.data.domain.Pageable pageable);

    /** Số giao dịch của một người theo từng trạng thái (cho các tab lọc) — mỗi dòng là [PaymentStatus, Long]. */
    @Query("SELECT p.status, COUNT(p) FROM Payment p WHERE p.user.id = :userId GROUP BY p.status")
    List<Object[]> countMineByStatus(@Param("userId") Long userId);

    /** Gói khóa học này đã từng có đơn mua chưa (quyết định xóa hẳn hay chỉ lưu trữ). */
    boolean existsByBundle_Id(Long bundleId);

    /** Khóa dòng khi hoàn tiền (11/11/2026) — chặn 2 admin cùng duyệt hoàn 1 giao dịch. */
    @org.springframework.data.jpa.repository.Lock(jakarta.persistence.LockModeType.PESSIMISTIC_WRITE)
    @org.springframework.data.jpa.repository.Query("SELECT p FROM Payment p WHERE p.id = :id")
    Optional<Payment> findByIdForUpdate(@org.springframework.data.repository.query.Param("id") Long id);
    List<Payment> findByUser_EmailOrderByCreatedAtDesc(String email);
    List<Payment> findByStatusAndCreatedAtBefore(PaymentStatus status, LocalDateTime before);

    /** Giỏ hàng (06/09/2026) — các Payment tạo cùng 1 lần gộp thanh toán chia sẻ chung giá
     * trị này, xem {@code Payment.orderGroupRef}. */
    List<Payment> findByOrderGroupRef(String orderGroupRef);

    /** Webhook thanh toán: khóa các dòng (PESSIMISTIC_WRITE) để 2 lần PayOS gọi lại đồng thời không cùng ghi nhận PAID + chia doanh thu 2 lần. */
    @org.springframework.data.jpa.repository.Lock(jakarta.persistence.LockModeType.PESSIMISTIC_WRITE)
    @org.springframework.data.jpa.repository.Query("SELECT p FROM Payment p WHERE p.orderGroupRef = :ref")
    List<Payment> findByOrderGroupRefForUpdate(@org.springframework.data.repository.query.Param("ref") String ref);

    @org.springframework.data.jpa.repository.Lock(jakarta.persistence.LockModeType.PESSIMISTIC_WRITE)
    @org.springframework.data.jpa.repository.Query("SELECT p FROM Payment p WHERE p.txnRef = :ref")
    Optional<Payment> findByTxnRefForUpdate(@org.springframework.data.repository.query.Param("ref") String ref);

    List<Payment> findByUser_IdAndStatusAndCourse_IdIn(Long userId, PaymentStatus status, java.util.Collection<Long> courseIds);

    @org.springframework.data.jpa.repository.EntityGraph(attributePaths = {"user", "course"})
    List<Payment> findAllByOrderByCreatedAtDesc();

    /**
     * Tra cứu giao dịch cho admin (20/11/2026): theo mã đơn/mã nhóm đơn/mã cổng, email/tên/ID người mua, tên/SĐT thanh toán, tên khóa học. Luôn phân trang;
     * {@code q} là mẫu LIKE chữ thường (hoặc null), {@code qId} là số nếu q là số (không thì -1).
     */
    @org.springframework.data.jpa.repository.EntityGraph(attributePaths = {"user", "course", "coupon"})
    @Query("SELECT p FROM Payment p JOIN p.user u JOIN p.course c WHERE (:status IS NULL OR p.status = :status) AND (:q IS NULL "
            + "OR LOWER(p.txnRef) LIKE :q OR LOWER(p.gatewayTxnNo) LIKE :q OR LOWER(p.orderGroupRef) LIKE :q OR LOWER(u.email) LIKE :q "
            + "OR LOWER(u.fullName) LIKE :q OR LOWER(p.billingName) LIKE :q OR p.billingPhone LIKE :q OR LOWER(c.title) LIKE :q "
            + "OR u.id = :qId OR p.id = :qId) ORDER BY p.createdAt DESC")
    org.springframework.data.domain.Page<Payment> searchForAdmin(@Param("q") String q, @Param("qId") long qId,
                                                                  @Param("status") PaymentStatus status,
                                                                  org.springframework.data.domain.Pageable pageable);

    /** Hạn mức coupon (15/09/2026, mở rộng) — chỉ đếm giao dịch đã THÀNH CÔNG, tránh giỏ hàng
     * bỏ dở/thất bại chiếm suất dùng của người khác. */
    long countByCoupon_IdAndStatus(Long couponId, PaymentStatus status);

    long countByCoupon_IdAndUser_IdAndStatus(Long couponId, Long userId, PaymentStatus status);

    /** BUG THẬT (03/10/2026) — dùng khi tái kiểm tra hạn mức coupon có LOCK (xem
     * {@code CouponRepository.lockForUpdate}): phải đếm luôn cả PENDING (không chỉ PAID) vì
     * mục đích là "giữ suất" ngay khi tạo đơn, tránh 2 đơn PENDING song song cùng vượt hạn mức
     * trước khi cả 2 kịp PAID. */
    long countByCoupon_IdAndStatusIn(Long couponId, List<PaymentStatus> statuses);

    long countByCoupon_IdAndUser_IdAndStatusIn(Long couponId, Long userId, List<PaymentStatus> statuses);

    /** Dashboard Giảng viên (15/09/2026, sửa lỗi) — doanh thu THỰC NHẬN (đã trừ phí nền tảng
     * BR-PAY-05) từ đầu tháng tới nay, thay số "15400000" gắn cứng cũ (đang chờ module Payment
     * — module đã có thật). */
    @Query("SELECT COALESCE(SUM(p.instructorEarning), 0) FROM Payment p "
            + "WHERE p.course.instructor.email = :email AND p.status = com.lms.common.enums.PaymentStatus.PAID "
            + "AND p.paidAt >= :monthStart")
    BigDecimal sumInstructorEarningSince(@Param("email") String email, @Param("monthStart") LocalDateTime monthStart);

    /** Dashboard Admin (29/09/2026, sửa lỗi) — doanh thu GỘP toàn nền tảng (mọi giảng viên),
     * thay số "15400000" gắn cứng cũ với TODO "chờ module Payment" — module đã có thật từ lâu. */
    @Query("SELECT COALESCE(SUM(p.amount), 0) FROM Payment p WHERE p.status = com.lms.common.enums.PaymentStatus.PAID")
    BigDecimal sumTotalRevenue();

    /** Sprint 3 mục 10 — Báo cáo doanh thu gộp/phí nền tảng/thực nhận theo khoảng thời gian cho 1
     * giảng viên. `start`/`end` là khoảng NỬA-MỞ [start, end) — tầng Service phải tự quy đổi
     * LocalDate sang LocalDateTime (BUG THẬT nếu truyền thẳng LocalDate: bị ép kiểu ngầm thành
     * `end 00:00:00`, mất trọn giao dịch trong ngày `end`). Trả 1 dòng duy nhất: [gross, platformFee, net, count]. */
    @Query("SELECT COALESCE(SUM(p.amount), 0), COALESCE(SUM(p.platformFee), 0), COALESCE(SUM(p.instructorEarning), 0), COUNT(p) "
            + "FROM Payment p WHERE p.course.instructor.email = :email AND p.status = com.lms.common.enums.PaymentStatus.PAID "
            + "AND p.paidAt >= :start AND p.paidAt < :end")
    List<Object[]> sumRevenueSummaryBetween(@Param("email") String email, @Param("start") LocalDateTime start, @Param("end") LocalDateTime end);

    /** Trang "Hiệu suất" > Doanh thu (19/09/2026, mở rộng) — danh sách giao dịch THÀNH CÔNG
     * trong khoảng thời gian chọn, trên mọi khóa của giảng viên. */
    @org.springframework.data.jpa.repository.EntityGraph(attributePaths = {"course", "coupon"})
    List<Payment> findByCourse_Instructor_EmailAndStatusAndPaidAtAfterOrderByPaidAtDesc(
            String email, PaymentStatus status, LocalDateTime after);

    /** Đối soát sổ cái (11/11/2026): đơn PAID có thu nhập nhưng chưa có dòng EARNING. */
    @org.springframework.data.jpa.repository.Query("SELECT p FROM Payment p WHERE p.status = com.lms.common.enums.PaymentStatus.PAID "
            + "AND p.instructorEarning > 0 AND NOT EXISTS (SELECT 1 FROM InstructorLedgerEntry e WHERE e.payment = p "
            + "AND e.entryType = com.lms.common.enums.LedgerEntryType.EARNING) ORDER BY p.id")
    List<Payment> findPaidMissingLedgerEarning(org.springframework.data.domain.Pageable pageable);

    /**
     * Số đơn + doanh thu + thu nhập giảng viên của các khóa của 1 giảng viên, gộp theo (khóa, nguồn) trong [start, end)
     * (11/11/2026, trang Chia sẻ). Mỗi dòng: [courseId, revenueSource, count, sum(amount)... ] — xem ShareStatsService.
     * Chỉ PAID nên đơn đã hoàn tiền tự bị loại.
     */
    @org.springframework.data.jpa.repository.Query("SELECT p.course.id, p.revenueSource, COUNT(p), COALESCE(SUM(p.instructorEarning), 0) "
            + "FROM Payment p WHERE p.course.instructor.email = :email AND p.status = com.lms.common.enums.PaymentStatus.PAID "
            + "AND p.paidAt >= :start AND p.paidAt < :end GROUP BY p.course.id, p.revenueSource")
    List<Object[]> aggregateSalesBySource(@org.springframework.data.repository.query.Param("email") String email,
                                          @org.springframework.data.repository.query.Param("start") java.time.LocalDateTime start,
                                          @org.springframework.data.repository.query.Param("end") java.time.LocalDateTime end);

    /** Số đơn đã thanh toán của 1 khóa trong [start, end) — thống kê hiệu quả quảng bá (Giai đoạn E). */
    @org.springframework.data.jpa.repository.Query("SELECT COUNT(p) FROM Payment p WHERE p.course.id = :courseId "
            + "AND p.status = com.lms.common.enums.PaymentStatus.PAID AND p.paidAt >= :start AND p.paidAt < :end")
    long countPaidBetween(@org.springframework.data.repository.query.Param("courseId") Long courseId,
                          @org.springframework.data.repository.query.Param("start") java.time.LocalDateTime start,
                          @org.springframework.data.repository.query.Param("end") java.time.LocalDateTime end);

    @org.springframework.data.jpa.repository.Query("SELECT COALESCE(SUM(p.amount), 0) FROM Payment p WHERE p.course.id = :courseId "
            + "AND p.status = com.lms.common.enums.PaymentStatus.PAID AND p.paidAt >= :start AND p.paidAt < :end")
    java.math.BigDecimal sumPaidBetween(@org.springframework.data.repository.query.Param("courseId") Long courseId,
                                        @org.springframework.data.repository.query.Param("start") java.time.LocalDateTime start,
                                        @org.springframework.data.repository.query.Param("end") java.time.LocalDateTime end);
}
