package com.lms.payment.service;

import com.lms.auth.entity.User;
import com.lms.auth.repository.UserRepository;
import com.lms.catalog.entity.Course;
import com.lms.catalog.repository.CourseRepository;
import com.lms.common.enums.CourseStatus;
import com.lms.common.enums.PaymentStatus;
import com.lms.common.exception.BusinessRuleViolationException;
import com.lms.common.exception.ResourceNotFoundException;
import com.lms.coupon.service.CouponService;
import com.lms.enrollment.repository.EnrollmentRepository;
import com.lms.enrollment.service.EnrollmentService;
import com.lms.common.exception.AccessDeniedDomainException;
import com.lms.payment.dto.PaymentDto.CreateBatchReq;
import com.lms.payment.dto.PaymentDto.CreateReq;
import com.lms.payment.entity.Payment;
import com.lms.payment.repository.PaymentRepository;
import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;
import vn.payos.PayOS;
import vn.payos.model.v2.paymentRequests.CreatePaymentLinkResponse;
import vn.payos.model.v2.paymentRequests.PaymentLink;
import vn.payos.model.v2.paymentRequests.PaymentLinkStatus;
import vn.payos.service.blocking.v2.paymentRequests.PaymentRequestsService;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Giỏ hàng (06/09/2026) — TÍNH NĂNG MỞ RỘNG, không nằm trong 49 use case đặc tả gốc.
 * Kiểm tra {@code createBatchPayment} (gộp thanh toán nhiều khóa qua 1 {@code orderGroupRef}
 * dùng chung, mỗi khóa vẫn 1 {@link Payment} riêng — BR-PAY-05) và {@code processIpn} phiên
 * bản nhận biết NHÓM (xác nhận CẢ NHÓM Payment cùng lúc khi cổng gọi lại đúng 1 lần).
 */
@ExtendWith(MockitoExtension.class)
class PaymentServiceTest {

    private static final String EMAIL = "student@lms.local";

    @Mock private com.lms.finance.debt.DebtGuard debtGuard;
    @Mock private PaymentRepository paymentRepository;
    @Mock private UserRepository userRepository;
    @Mock private CourseRepository courseRepository;
    @Mock private EnrollmentRepository enrollmentRepository;
    @Mock private EnrollmentService enrollmentService;
    @Mock private PayOS payOS;
    @Mock private PaymentRequestsService paymentRequestsService;
    @Mock private CouponService couponService;
    @Mock private com.lms.payment.repository.CartItemRepository cartItemRepository;
    @Mock private com.lms.bundle.repository.CourseBundleRepository bundleRepository;
    @Mock private com.lms.catalog.service.CourseAccessService courseAccessService;
    @Mock private com.lms.common.service.SystemConfigService systemConfigService;
    @Mock private com.lms.finance.service.LedgerService ledgerService;

    @InjectMocks
    private PaymentService paymentService;

    private User user;
    private Course courseA;
    private Course courseB;

    @BeforeEach
    void setUp() {
        user = new User();
        user.setId(1L);
        user.setEmail(EMAIL);

        courseA = new Course();
        courseA.setId(10L);
        courseA.setTitle("Unity co ban");
        courseA.setStatus(CourseStatus.PUBLISHED);
        courseA.setIsFree(false);
        courseA.setPrice(new BigDecimal("200000"));
        courseA.setReferralCode("ref-course-a");

        courseB = new Course();
        courseB.setId(20L);
        courseB.setTitle("Blender nang cao");
        courseB.setStatus(CourseStatus.PUBLISHED);
        courseB.setIsFree(false);
        courseB.setPrice(new BigDecimal("300000"));
        courseB.setReferralCode("ref-course-b");

        lenient().when(userRepository.findByEmail(EMAIL)).thenReturn(Optional.of(user));
        lenient().when(courseRepository.findById(10L)).thenReturn(Optional.of(courseA));
        lenient().when(courseRepository.findById(20L)).thenReturn(Optional.of(courseB));
        lenient().when(enrollmentRepository.existsByUser_IdAndCourse_Id(1L, 10L)).thenReturn(false);
        lenient().when(enrollmentRepository.existsByUser_IdAndCourse_Id(1L, 20L)).thenReturn(false);
        lenient().when(paymentRepository.save(any(Payment.class))).thenAnswer(inv -> inv.getArgument(0));
        // Coupon (15/09/2026, mở rộng) — mặc định KHÔNG có coupon nào áp dụng, giữ đúng amount
        // = giá gốc cho các test hiện có; có test riêng cho coupon ở CouponServiceTest.
        // Tỷ lệ chia lấy từ cấu hình (11/11/2026): mặc định mock trả đúng giá trị mặc định người gọi
        // truyền vào → giữ nguyên hành vi cũ 37/63 và 97/3 cho các test hiện có.
        lenient().when(systemConfigService.getDecimal(org.mockito.ArgumentMatchers.anyString(), any()))
                .thenAnswer(inv -> inv.getArgument(1));
        lenient().when(payOS.paymentRequests()).thenReturn(paymentRequestsService);
        lenient().when(paymentRequestsService.create(any())).thenReturn(stubPayosLink());
        lenient().when(couponService.resolveBestPrice(any(Course.class), any(), any())).thenAnswer(inv -> {
            Course c = inv.getArgument(0);
            return new CouponService.PricingResult(c.getPrice(), c.getPrice(), null, true);
        });
    }

    private static CreatePaymentLinkResponse stubPayosLink() {
        return CreatePaymentLinkResponse.builder()
                .bin("970422").accountNumber("0000000000").accountName("LMS TEST").amount(500000L)
                .description("Thanh toan test").orderCode(123456789L).currency("VND")
                .paymentLinkId("test-link-id").status(PaymentLinkStatus.PENDING).expiredAt(0L)
                .checkoutUrl("https://payos.example/checkout/abc").qrCode("test-qr").build();
    }

    // ── createBatchPayment ─────────────────────────────────────────────

    @Test
    void createBatchPayment_payos_createsOnePaymentPerCourseWithSharedGroupRefAndDistinctTxnRef() {
        when(payOS.paymentRequests()).thenReturn(paymentRequestsService);
        // CreatePaymentLinkResponse dung Lombok @NonNull tren moi field cua constructor day
        // du ma builder() goi ben trong — phai truyen du gia tri, khong chi rieng checkoutUrl.
        when(paymentRequestsService.create(any())).thenReturn(
                CreatePaymentLinkResponse.builder()
                        .bin("970422")
                        .accountNumber("0000000000")
                        .accountName("LMS TEST")
                        .amount(500000L)
                        .description("Thanh toan test")
                        .orderCode(123456789L)
                        .currency("VND")
                        .paymentLinkId("test-link-id")
                        .status(PaymentLinkStatus.PENDING)
                        .expiredAt(0L)
                        .checkoutUrl("https://payos.example/checkout/abc")
                        .qrCode("test-qr")
                        .build());

        var result = paymentService.createBatchPayment(
                EMAIL, new CreateBatchReq(List.of(10L, 20L), "PAYOS", "Nguyen Van A", "0900000000", null, null, null));

        assertThat(result.paymentUrl()).isEqualTo("https://payos.example/checkout/abc");

        ArgumentCaptor<Payment> captor = ArgumentCaptor.forClass(Payment.class);
        verify(paymentRepository, times(2)).save(captor.capture());
        List<Payment> saved = captor.getAllValues();
        assertThat(saved).extracting(Payment::getCourse).containsExactlyInAnyOrder(courseA, courseB);
        assertThat(saved).extracting(Payment::getAmount).containsExactlyInAnyOrder(new BigDecimal("200000"), new BigDecimal("300000"));
        assertThat(saved).extracting(Payment::getStatus).containsOnly(PaymentStatus.PENDING);
        // Chung 1 orderGroupRef (ca nhom), nhung txnRef TUNG dong van khac nhau (giu dung
        // rang buoc UNIQUE cu tren cot txn_ref).
        assertThat(saved.get(0).getOrderGroupRef()).isEqualTo(saved.get(1).getOrderGroupRef());
        assertThat(saved.get(0).getTxnRef()).isNotEqualTo(saved.get(1).getTxnRef());
    }

    @Test
    void createBatchPayment_oneCourseIsFree_throwsWithoutSavingAnyPayment() {
        courseB.setIsFree(true);

        assertThatThrownBy(() -> paymentService.createBatchPayment(
                EMAIL, new CreateBatchReq(List.of(10L, 20L), "PAYOS", null, null, null, null, null)))
                .isInstanceOf(BusinessRuleViolationException.class);

        verify(paymentRepository, never()).save(any());
    }

    @Test
    void createBatchPayment_oneCourseAlreadyOwned_throwsWithoutSavingAnyPayment() {
        when(enrollmentRepository.existsByUser_IdAndCourse_Id(1L, 20L)).thenReturn(true);

        assertThatThrownBy(() -> paymentService.createBatchPayment(
                EMAIL, new CreateBatchReq(List.of(10L, 20L), "PAYOS", null, null, null, null, null)))
                .isInstanceOf(BusinessRuleViolationException.class);

        verify(paymentRepository, never()).save(any());
    }

    @Test
    void createBatchPayment_emptyCourseList_throws() {
        assertThatThrownBy(() -> paymentService.createBatchPayment(EMAIL, new CreateBatchReq(List.of(), "PAYOS", null, null, null, null, null)))
                .isInstanceOf(BusinessRuleViolationException.class);
    }

    @Test
    void createBatchPayment_nonPayosMethod_isRejectedBeforeSavingAnything() {
        assertThatThrownBy(() -> paymentService.createBatchPayment(
                EMAIL, new CreateBatchReq(List.of(10L, 20L), "VNPAY", null, null, null, null, null)))
                .isInstanceOf(BusinessRuleViolationException.class);
        verify(paymentRepository, never()).save(any());
    }

    @Test
    void createPayment_nonPayosMethod_isRejectedBeforeSavingAnything() {
        assertThatThrownBy(() -> paymentService.createPayment(
                EMAIL, new CreateReq(10L, "VNPAY", null, null, null, null, null)))
                .isInstanceOf(BusinessRuleViolationException.class);
        verify(paymentRepository, never()).save(any());
    }

    // ── processIpn (nhận biết nhóm) ─────────────────────────────────────

    @Test
    void processIpn_singlePaymentNoGroup_marksPaidAndCreatesEnrollment_unchangedBehavior() {
        Payment payment = pendingPayment("txn-1", null, courseA, new BigDecimal("200000"));
        when(paymentRepository.findByOrderGroupRefForUpdate("txn-1")).thenReturn(List.of());
        when(paymentRepository.findByTxnRefForUpdate("txn-1")).thenReturn(Optional.of(payment));

        paymentService.processIpn("txn-1", "GW-1", true);

        assertThat(payment.getStatus()).isEqualTo(PaymentStatus.PAID);
        // Chia doanh thu 2 mức (20/09/2026) — ORGANIC (mặc định): nền tảng 63% / Giảng viên 37%.
        assertThat(payment.getPlatformFee()).isEqualByComparingTo("126000");
        assertThat(payment.getInstructorEarning()).isEqualByComparingTo("74000");
        verify(enrollmentService).createFromPayment(payment);
    }

    @Test
    void processIpn_groupOfMultiplePayments_marksAllPaidAndCreatesEnrollmentForEach() {
        Payment p1 = pendingPayment("txn-1", "GROUP-1", courseA, new BigDecimal("200000"));
        Payment p2 = pendingPayment("txn-2", "GROUP-1", courseB, new BigDecimal("300000"));
        when(paymentRepository.findByOrderGroupRefForUpdate("GROUP-1")).thenReturn(List.of(p1, p2));

        paymentService.processIpn("GROUP-1", "GW-GROUP", true);

        assertThat(p1.getStatus()).isEqualTo(PaymentStatus.PAID);
        assertThat(p2.getStatus()).isEqualTo(PaymentStatus.PAID);
        verify(enrollmentService).createFromPayment(p1);
        verify(enrollmentService).createFromPayment(p2);
    }

    @Test
    void processIpn_alreadyPaid_isIdempotentAndDoesNotReprocess() {
        Payment payment = pendingPayment("txn-1", null, courseA, new BigDecimal("200000"));
        payment.setStatus(PaymentStatus.PAID);
        when(paymentRepository.findByOrderGroupRefForUpdate("txn-1")).thenReturn(List.of());
        when(paymentRepository.findByTxnRefForUpdate("txn-1")).thenReturn(Optional.of(payment));

        paymentService.processIpn("txn-1", "GW-1", true);

        verify(enrollmentService, never()).createFromPayment(any());
    }

    @Test
    void processIpn_notFound_throws() {
        when(paymentRepository.findByOrderGroupRefForUpdate("missing")).thenReturn(List.of());
        when(paymentRepository.findByTxnRefForUpdate("missing")).thenReturn(Optional.empty());

        assertThatThrownBy(() -> paymentService.processIpn("missing", "GW", true))
                .isInstanceOf(ResourceNotFoundException.class);
    }

    @Test
    void processIpn_failure_marksFailedWithoutCreatingEnrollment() {
        Payment payment = pendingPayment("txn-1", null, courseA, new BigDecimal("200000"));
        when(paymentRepository.findByOrderGroupRefForUpdate("txn-1")).thenReturn(List.of());
        when(paymentRepository.findByTxnRefForUpdate("txn-1")).thenReturn(Optional.of(payment));

        paymentService.processIpn("txn-1", "GW-1", false);

        assertThat(payment.getStatus()).isEqualTo(PaymentStatus.FAILED);
        verify(enrollmentService, never()).createFromPayment(any());
    }

    // ── "Đăng ký (Quyền riêng tư)" kiểu Udemy (19/09/2026) ─────────────────

    @Test
    void createPayment_courseAccessDenied_throwsAndNeverSavesPayment() {
        doThrow(new AccessDeniedDomainException("Mật khẩu đăng ký không đúng."))
                .when(courseAccessService).verifyCanEnroll(courseA, EMAIL, "sai-mat-khau");

        assertThatThrownBy(() -> paymentService.createPayment(
                EMAIL, new CreateReq(10L, "PAYOS", null, null, null, "sai-mat-khau", null)))
                .isInstanceOf(AccessDeniedDomainException.class);
        verify(paymentRepository, never()).save(any());
    }

    @Test
    void createBatchPayment_courseAccessDenied_throwsWithoutSavingAnyPayment() {
        lenient().doThrow(new AccessDeniedDomainException("Khóa học riêng tư có mật khẩu chỉ hỗ trợ mua trực tiếp, không thể thêm vào giỏ hàng."))
                .when(courseAccessService).verifyCanAddToCart(any(), any());

        assertThatThrownBy(() -> paymentService.createBatchPayment(
                EMAIL, new CreateBatchReq(List.of(10L, 20L), "PAYOS", null, null, null, null, null)))
                .isInstanceOf(AccessDeniedDomainException.class);
        verify(paymentRepository, never()).save(any());
    }

    // ── Chia doanh thu 2 mức (20/09/2026) ──────────────────────────────

    @Test
    void createPayment_matchingReferralCode_setsInstructorReferralSource() {
        ArgumentCaptor<Payment> captor = ArgumentCaptor.forClass(Payment.class);

        paymentService.createPayment(EMAIL, new CreateReq(10L, "PAYOS", null, null, null, null, "ref-course-a"));

        verify(paymentRepository, times(2)).save(captor.capture()); // PAYOS lưu 2 lần: tạo đơn rồi gán txnRef
        assertThat(captor.getValue().getRevenueSource()).isEqualTo(com.lms.common.enums.RevenueSource.INSTRUCTOR_REFERRAL);
    }

    @Test
    void createPayment_mismatchedReferralCode_staysOrganic() {
        ArgumentCaptor<Payment> captor = ArgumentCaptor.forClass(Payment.class);

        paymentService.createPayment(EMAIL, new CreateReq(10L, "PAYOS", null, null, null, null, "khong-khop"));

        verify(paymentRepository, times(2)).save(captor.capture()); // PAYOS lưu 2 lần: tạo đơn rồi gán txnRef
        assertThat(captor.getValue().getRevenueSource()).isEqualTo(com.lms.common.enums.RevenueSource.ORGANIC);
    }

    @Test
    void createPayment_noReferralCode_defaultsToOrganic() {
        ArgumentCaptor<Payment> captor = ArgumentCaptor.forClass(Payment.class);

        paymentService.createPayment(EMAIL, new CreateReq(10L, "PAYOS", null, null, null, null, null));

        verify(paymentRepository, times(2)).save(captor.capture()); // PAYOS lưu 2 lần: tạo đơn rồi gán txnRef
        assertThat(captor.getValue().getRevenueSource()).isEqualTo(com.lms.common.enums.RevenueSource.ORGANIC);
    }

    @Test
    void createBatchPayment_referralCodePerCourse_appliesOnlyToMatchingCourse() {
        ArgumentCaptor<Payment> captor = ArgumentCaptor.forClass(Payment.class);

        paymentService.createBatchPayment(EMAIL, new CreateBatchReq(
                List.of(10L, 20L), "PAYOS", null, null, null,
                java.util.Map.of(10L, "ref-course-a"), null));

        verify(paymentRepository, times(2)).save(captor.capture());
        List<Payment> saved = captor.getAllValues();
        Payment paymentA = saved.stream().filter(p -> p.getCourse() == courseA).findFirst().orElseThrow();
        Payment paymentB = saved.stream().filter(p -> p.getCourse() == courseB).findFirst().orElseThrow();
        assertThat(paymentA.getRevenueSource()).isEqualTo(com.lms.common.enums.RevenueSource.INSTRUCTOR_REFERRAL);
        assertThat(paymentB.getRevenueSource()).isEqualTo(com.lms.common.enums.RevenueSource.ORGANIC);
    }

    @Test
    void processIpn_instructorReferralSource_appliesNinetySevenThreeSplit() {
        Payment payment = pendingPayment("txn-1", null, courseA, new BigDecimal("200000"));
        payment.setRevenueSource(com.lms.common.enums.RevenueSource.INSTRUCTOR_REFERRAL);
        when(paymentRepository.findByOrderGroupRefForUpdate("txn-1")).thenReturn(List.of());
        when(paymentRepository.findByTxnRefForUpdate("txn-1")).thenReturn(Optional.of(payment));

        paymentService.processIpn("txn-1", "GW-1", true);

        assertThat(payment.getPlatformFee()).isEqualByComparingTo("6000");
        assertThat(payment.getInstructorEarning()).isEqualByComparingTo("194000");
    }

    // ── Thay đơn PENDING cũ khi thanh toán lại (Back từ PayOS) ───────────

    @Test
    void createPayment_oldPendingPaymentForSameCourse_isCancelledAndMarkedFailed() {
        Payment old = pendingPayment("111222333", null, courseA, new BigDecimal("200000"));
        when(paymentRepository.findByUser_IdAndStatusAndCourse_IdIn(1L, PaymentStatus.PENDING, List.of(10L)))
                .thenReturn(List.of(old));

        paymentService.createPayment(EMAIL, new CreateReq(10L, "PAYOS", null, null, null, null, null));

        verify(paymentRequestsService).cancel(111222333L, "Thay bằng đơn thanh toán mới");
        assertThat(old.getStatus()).isEqualTo(PaymentStatus.FAILED);
    }

    @Test
    void createPayment_cancelOldLinkFails_keepsOldPaymentPending() {
        Payment old = pendingPayment("111222333", null, courseA, new BigDecimal("200000"));
        when(paymentRepository.findByUser_IdAndStatusAndCourse_IdIn(1L, PaymentStatus.PENDING, List.of(10L)))
                .thenReturn(List.of(old));
        when(paymentRequestsService.cancel(any(Long.class), any(String.class))).thenThrow(new RuntimeException("da thanh toan"));

        paymentService.createPayment(EMAIL, new CreateReq(10L, "PAYOS", null, null, null, null, null));

        assertThat(old.getStatus()).isEqualTo(PaymentStatus.PENDING);
    }

    @Test
    void createPayment_cancelFailsButLinkAlreadyExpired_marksOldPaymentFailed() {
        Payment old = pendingPayment("111222333", null, courseA, new BigDecimal("200000"));
        when(paymentRepository.findByUser_IdAndStatusAndCourse_IdIn(1L, PaymentStatus.PENDING, List.of(10L)))
                .thenReturn(List.of(old));
        when(paymentRequestsService.cancel(any(Long.class), any(String.class))).thenThrow(new RuntimeException("het han"));
        PaymentLink expiredLink = org.mockito.Mockito.mock(PaymentLink.class);
        when(expiredLink.getStatus()).thenReturn(PaymentLinkStatus.EXPIRED);
        when(paymentRequestsService.get(any(Long.class))).thenReturn(expiredLink);

        paymentService.createPayment(EMAIL, new CreateReq(10L, "PAYOS", null, null, null, null, null));

        assertThat(old.getStatus()).isEqualTo(PaymentStatus.FAILED);
    }

    // ── cancelPending (học viên hủy ở PayOS) ────────────────────────────

    @Test
    void cancelPending_ownerPendingPayment_becomesFailed() {
        Payment payment = pendingPayment("txn-1", null, courseA, new BigDecimal("200000"));
        payment.setUser(user);
        when(paymentRepository.findByOrderGroupRef("txn-1")).thenReturn(List.of());
        when(paymentRepository.findByTxnRef("txn-1")).thenReturn(Optional.of(payment));

        paymentService.cancelPending(EMAIL, "txn-1");

        assertThat(payment.getStatus()).isEqualTo(PaymentStatus.FAILED);
    }

    @Test
    void cancelPending_otherUsersPayment_isRejectedAndUntouched() {
        Payment payment = pendingPayment("txn-1", null, courseA, new BigDecimal("200000"));
        User other = new User();
        other.setEmail("khac@example.com");
        payment.setUser(other);
        when(paymentRepository.findByOrderGroupRef("txn-1")).thenReturn(List.of());
        when(paymentRepository.findByTxnRef("txn-1")).thenReturn(Optional.of(payment));

        assertThatThrownBy(() -> paymentService.cancelPending(EMAIL, "txn-1"))
                .isInstanceOf(AccessDeniedDomainException.class);
        assertThat(payment.getStatus()).isEqualTo(PaymentStatus.PENDING);
    }

    @Test
    void cancelPending_alreadyPaid_isNotDowngraded() {
        Payment payment = pendingPayment("txn-1", null, courseA, new BigDecimal("200000"));
        payment.setUser(user);
        payment.setStatus(PaymentStatus.PAID);
        when(paymentRepository.findByOrderGroupRef("txn-1")).thenReturn(List.of());
        when(paymentRepository.findByTxnRef("txn-1")).thenReturn(Optional.of(payment));

        paymentService.cancelPending(EMAIL, "txn-1");

        assertThat(payment.getStatus()).isEqualTo(PaymentStatus.PAID);
    }

    // ── Tỷ lệ chia lấy từ cấu hình + sổ cái (11/11/2026) ───────────────

    @Test
    void processIpn_defaultConfig_storesPlatformRateAndRecordsLedgerEarning() {
        Payment payment = pendingPayment("txn-1", null, courseA, new BigDecimal("200000"));
        when(paymentRepository.findByOrderGroupRefForUpdate("txn-1")).thenReturn(List.of());
        when(paymentRepository.findByTxnRefForUpdate("txn-1")).thenReturn(Optional.of(payment));

        paymentService.processIpn("txn-1", "GW-1", true);

        assertThat(payment.getPlatformRate()).isEqualByComparingTo("0.63");
        verify(ledgerService).recordEarning(payment);
    }

    @Test
    void processIpn_adminChangedOrganicShareTo70_appliesNewRateToNewOrder() {
        // Admin đổi organic sang giảng viên 70% → nền tảng 30%.
        when(systemConfigService.getDecimal(
                com.lms.finance.FinanceConfigKeys.REVENUE_ORGANIC_INSTRUCTOR_PCT,
                com.lms.finance.FinanceConfigKeys.DEFAULT_ORGANIC_INSTRUCTOR_PCT))
                .thenReturn(new BigDecimal("70"));
        Payment payment = pendingPayment("txn-1", null, courseA, new BigDecimal("200000"));
        when(paymentRepository.findByOrderGroupRefForUpdate("txn-1")).thenReturn(List.of());
        when(paymentRepository.findByTxnRefForUpdate("txn-1")).thenReturn(Optional.of(payment));

        paymentService.processIpn("txn-1", "GW-1", true);

        assertThat(payment.getPlatformRate()).isEqualByComparingTo("0.30");
        assertThat(payment.getPlatformFee()).isEqualByComparingTo("60000");
        assertThat(payment.getInstructorEarning()).isEqualByComparingTo("140000");
    }

    @Test
    void processIpn_referralOrder_usesReferralShareFromConfig() {
        when(systemConfigService.getDecimal(
                com.lms.finance.FinanceConfigKeys.REVENUE_REFERRAL_INSTRUCTOR_PCT,
                com.lms.finance.FinanceConfigKeys.DEFAULT_REFERRAL_INSTRUCTOR_PCT))
                .thenReturn(new BigDecimal("90"));
        Payment payment = pendingPayment("txn-1", null, courseA, new BigDecimal("200000"));
        payment.setRevenueSource(com.lms.common.enums.RevenueSource.INSTRUCTOR_REFERRAL);
        when(paymentRepository.findByOrderGroupRefForUpdate("txn-1")).thenReturn(List.of());
        when(paymentRepository.findByTxnRefForUpdate("txn-1")).thenReturn(Optional.of(payment));

        paymentService.processIpn("txn-1", "GW-1", true);

        assertThat(payment.getPlatformRate()).isEqualByComparingTo("0.10");
        assertThat(payment.getPlatformFee()).isEqualByComparingTo("20000");
        assertThat(payment.getInstructorEarning()).isEqualByComparingTo("180000");
    }

    @Test
    void processIpn_oddAmount_roundsPlatformFeeHalfUpToWholeVnd() {
        // 100001 x 0.63 = 63000.63 -> 63001 ; giảng viên = 100001 - 63001 = 37000
        Payment payment = pendingPayment("txn-1", null, courseA, new BigDecimal("100001"));
        when(paymentRepository.findByOrderGroupRefForUpdate("txn-1")).thenReturn(List.of());
        when(paymentRepository.findByTxnRefForUpdate("txn-1")).thenReturn(Optional.of(payment));

        paymentService.processIpn("txn-1", "GW-1", true);

        assertThat(payment.getPlatformFee()).isEqualByComparingTo("63001");
        assertThat(payment.getInstructorEarning()).isEqualByComparingTo("37000");
        assertThat(payment.getPlatformFee().scale()).isZero();
    }

    @Test
    void processIpn_failedPayment_doesNotRecordLedger() {
        Payment payment = pendingPayment("txn-1", null, courseA, new BigDecimal("200000"));
        when(paymentRepository.findByOrderGroupRefForUpdate("txn-1")).thenReturn(List.of());
        when(paymentRepository.findByTxnRefForUpdate("txn-1")).thenReturn(Optional.of(payment));

        paymentService.processIpn("txn-1", "GW-1", false);

        assertThat(payment.getStatus()).isEqualTo(PaymentStatus.FAILED);
        assertThat(payment.getPlatformRate()).isNull();
        verify(ledgerService, never()).recordEarning(any());
    }

    @Test
    void processIpn_calledTwice_recordsLedgerOnlyOnce() {
        Payment payment = pendingPayment("txn-1", null, courseA, new BigDecimal("200000"));
        when(paymentRepository.findByOrderGroupRefForUpdate("txn-1")).thenReturn(List.of());
        when(paymentRepository.findByTxnRefForUpdate("txn-1")).thenReturn(Optional.of(payment));

        paymentService.processIpn("txn-1", "GW-1", true);
        paymentService.processIpn("txn-1", "GW-1", true);

        verify(ledgerService, times(1)).recordEarning(payment);
    }

    // ── Giảng viên không được tự mua khóa của mình (11/11/2026) ────────

    @Test
    void processIpn_paidAmountMismatch_doesNotMarkPaidNorEnroll() {
        Payment payment = pendingPayment("txn-1", null, courseA, new BigDecimal("200000"));
        when(paymentRepository.findByOrderGroupRefForUpdate("txn-1")).thenReturn(List.of());
        when(paymentRepository.findByTxnRefForUpdate("txn-1")).thenReturn(Optional.of(payment));

        paymentService.processIpn("txn-1", "GW-1", true, 2000L);

        assertThat(payment.getStatus()).isEqualTo(PaymentStatus.PENDING);
        verify(enrollmentService, never()).createFromPayment(any());
    }

    @Test
    void processIpn_paidAmountMatchesGroupTotal_marksPaid() {
        Payment p1 = pendingPayment("txn-1", "GROUP-1", courseA, new BigDecimal("200000"));
        Payment p2 = pendingPayment("txn-2", "GROUP-1", courseB, new BigDecimal("300000"));
        when(paymentRepository.findByOrderGroupRefForUpdate("GROUP-1")).thenReturn(List.of(p1, p2));

        paymentService.processIpn("GROUP-1", "GW-GROUP", true, 500000L);

        assertThat(p1.getStatus()).isEqualTo(PaymentStatus.PAID);
        assertThat(p2.getStatus()).isEqualTo(PaymentStatus.PAID);
    }

    @Test
    void createPayment_instructorBuysOwnCourse_isRejectedBeforeAnyPayment() {
        courseA.setInstructor(user);

        assertThatThrownBy(() -> paymentService.createPayment(
                EMAIL, new CreateReq(10L, "PAYOS", null, null, null, null, "ref-course-a")))
                .isInstanceOf(BusinessRuleViolationException.class)
                .hasMessageContaining("BR-PAY-06");

        verify(paymentRepository, never()).save(any());
    }

    @Test
    void createBatchPayment_containsOwnCourse_isRejectedWithoutSavingAnyPayment() {
        courseB.setInstructor(user);

        assertThatThrownBy(() -> paymentService.createBatchPayment(
                EMAIL, new CreateBatchReq(List.of(10L, 20L), "PAYOS", null, null, null, null, null)))
                .isInstanceOf(BusinessRuleViolationException.class)
                .hasMessageContaining("BR-PAY-06");

        verify(paymentRepository, never()).save(any());
    }

    private Payment pendingPayment(String txnRef, String orderGroupRef, Course course, BigDecimal amount) {
        Payment payment = new Payment();
        payment.setTxnRef(txnRef);
        payment.setOrderGroupRef(orderGroupRef);
        payment.setAmount(amount);
        payment.setStatus(PaymentStatus.PENDING);
        payment.setUser(user);
        payment.setCourse(course);
        return payment;
    }
}
