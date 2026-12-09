package com.lms.payment.controller;

import com.lms.common.util.SafeErrors;
import com.lms.payment.dto.PaymentDto;
import com.lms.payment.service.PaymentService;
import jakarta.validation.Valid;
import java.security.Principal;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;
import vn.payos.PayOS;
import vn.payos.model.webhooks.WebhookData;
import vn.payos.model.webhooks.Webhook;

@Slf4j
@RestController
@RequestMapping("/api/v1/payments")
@RequiredArgsConstructor
public class PaymentController {
    private final PaymentService paymentService;
    private final PayOS payOS;
    private final com.lms.finance.debt.DebtService debtService;

    @PostMapping("/create")
    @PreAuthorize("hasAnyRole('STUDENT', 'INSTRUCTOR')")
    public ResponseEntity<PaymentDto.PaymentUrlRes> createPayment(
            Principal principal,
            @Valid @RequestBody PaymentDto.CreateReq req) {
        return ResponseEntity.ok(paymentService.createPayment(principal.getName(), req));
    }

    /** Giỏ hàng (06/09/2026, mở rộng ngoài đặc tả gốc) — gộp thanh toán nhiều khóa học đã
     * chọn (checkbox) trong 1 lần "Proceed to Checkout" từ trang giỏ hàng. */
    @PostMapping("/create-batch")
    @PreAuthorize("hasAnyRole('STUDENT', 'INSTRUCTOR')")
    public ResponseEntity<PaymentDto.PaymentUrlRes> createBatchPayment(
            Principal principal,
            @Valid @RequestBody PaymentDto.CreateBatchReq req) {
        return ResponseEntity.ok(paymentService.createBatchPayment(principal.getName(), req));
    }

    /** Học viên bấm hủy ở PayOS — đánh dấu đơn PENDING của chính mình thành FAILED. */
    @PostMapping("/cancel")
    @PreAuthorize("hasAnyRole('STUDENT', 'INSTRUCTOR')")
    public ResponseEntity<java.util.Map<String, String>> cancelPayment(
            Principal principal,
            @RequestParam String orderCode) {
        paymentService.cancelPending(principal.getName(), orderCode);
        return ResponseEntity.ok(java.util.Map.of("status", "ok"));
    }

    /**
     * Endpoint IPN giả lập để test — CHỈ Admin gọi được.
     *
     * <p>BUG BẢO MẬT THẬT (07/10/2026, phát hiện khi làm luồng checkout mobile): endpoint này
     * trước đây KHÔNG có {@code @PreAuthorize} và KHÔNG verify chữ ký gì cả — ai biết
     * {@code txnRef} của 1 giao dịch (vd đoán được format 8 ký tự, hoặc rò rỉ qua log/URL) đều
     * tự đánh dấu PAID được, ghi danh khóa học miễn phí bất hợp pháp. Không có
     * {@code SPRING_PROFILES_ACTIVE} riêng cho production trong dự án này (server đang chạy
     * public vẫn mang profile "dev") nên {@code @Profile("dev")} không chặn được — phải chặn
     * bằng quyền ADMIN thật sự.
     */
    @PostMapping("/ipn-mock")
    @PreAuthorize("hasRole('ADMIN')")
    public ResponseEntity<java.util.Map<String, String>> mockIpn(
            @RequestParam String txnRef,
            @RequestParam String gatewayTxnNo,
            @RequestParam boolean isSuccess) {
        paymentService.processIpn(txnRef, gatewayTxnNo, isSuccess);
        return ResponseEntity.ok(java.util.Map.of("status", "ok"));
    }

    /**
     * Webhook chính thức của PayOS. PayOS sẽ gọi vào đây khi có cập nhật giao dịch.
     * Cần cấu hình URL webhook này trên Dashboard của PayOS (ví dụ: https://domain.com/api/v1/payments/payos/webhook).
     */
    @PostMapping("/payos/webhook")
    public ResponseEntity<java.util.Map<String, Object>> payosWebhook(@RequestBody Webhook webhookBody) {
        try {
            // Verify signature với checksumKey để đảm bảo request gửi từ PayOS
            WebhookData data = payOS.webhooks().verify(webhookBody);
            
            // Xử lý IPN (lấy orderCode làm txnRef)
            // Trả nợ của giảng viên dùng dải orderCode riêng (>= 1e12): xử lý riêng, không đi vào luồng đơn mua khóa.
            if (debtService.handleWebhook(data.getOrderCode(), data.getAmount(), data.getPaymentLinkId(), data.getCode())) {
                return ResponseEntity.ok(java.util.Map.of("success", true));
            }
            String txnRef = String.valueOf(data.getOrderCode());
            String gatewayTxnNo = String.valueOf(data.getPaymentLinkId());
            
            // Chữ ký đã được verify ở trên, nhưng webhook còn mang cả giao dịch THẤT BẠI (code != "00") và số tiền thực thu:
            // chỉ ghi nhận thanh toán khi code = "00" và số tiền khớp đơn (đối chiếu trong processIpn).
            if (!"00".equals(data.getCode())) {
                log.info("Webhook PayOS {} có code={} (không thành công) — không ghi nhận thanh toán", txnRef, data.getCode());
                return ResponseEntity.ok(java.util.Map.of("success", true));
            }
            paymentService.processIpn(txnRef, gatewayTxnNo, true, data.getAmount());
            
            return ResponseEntity.ok(java.util.Map.of("success", true));
        } catch (com.lms.common.exception.ResourceNotFoundException e) {
            log.warn("Webhook test từ PayOS hoặc giao dịch không tồn tại: {}", SafeErrors.scrub(e));
            // Trả về 200 OK để PayOS lưu được Webhook URL (bỏ qua lỗi không tìm thấy đơn hàng test)
            return ResponseEntity.ok(java.util.Map.of("success", true, "message", "Test webhook OK"));
        } catch (Exception e) {
            log.error("Lỗi xác thực hoặc xử lý PayOS Webhook", e);
            return ResponseEntity.badRequest().body(java.util.Map.of(
                    "success", false,
                    "message", "Invalid webhook data"
            ));
        }
    }

    @GetMapping("/mine")
    @PreAuthorize("hasAnyRole('STUDENT', 'INSTRUCTOR')")
    public ResponseEntity<java.util.List<PaymentDto.Res>> getMyPayments(Principal principal) {
        return ResponseEntity.ok(paymentService.getMyPayments(principal.getName()));
    }

    /**
     * Lịch sử giao dịch của chính mình (20/11/2026): lọc nhóm trạng thái (SUCCESS/PENDING/FAILED/REFUNDED), khoảng ngày, từ khóa; phân trang; kèm số lượng từng nhóm.
     * {@code /mine} (không phân trang) vẫn giữ cho các nơi cần toàn bộ danh sách nhỏ của chính người dùng.
     */
    @GetMapping("/mine/search")
    @PreAuthorize("hasAnyRole('STUDENT', 'INSTRUCTOR')")
    public ResponseEntity<PaymentDto.MinePage> searchMyPayments(
            Principal principal,
            @RequestParam(required = false) String status,
            @RequestParam(required = false) String q,
            @RequestParam(required = false) @org.springframework.format.annotation.DateTimeFormat(iso = org.springframework.format.annotation.DateTimeFormat.ISO.DATE) java.time.LocalDate from,
            @RequestParam(required = false) @org.springframework.format.annotation.DateTimeFormat(iso = org.springframework.format.annotation.DateTimeFormat.ISO.DATE) java.time.LocalDate to,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "10") int size) {
        return ResponseEntity.ok(paymentService.searchMine(principal.getName(), status, from, to, q, page, size));
    }

    /** Tra cứu giao dịch (admin): theo từ khóa và/hoặc trạng thái, phân trang. Thay cho {@code /admin/all} (đã bỏ vì tải toàn bộ giao dịch). */
    @GetMapping("/admin/search")
    @PreAuthorize("hasRole('ADMIN')")
    public ResponseEntity<PaymentDto.AdminPage> searchPayments(
            @RequestParam(required = false) String q,
            @RequestParam(required = false) com.lms.common.enums.PaymentStatus status,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size) {
        return ResponseEntity.ok(paymentService.searchPayments(q, status, page, size));
    }
}
