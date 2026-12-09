package com.lms.auth.dto;

public class AuthResponseDto {

    /**
     * Kết quả đăng nhập. Tài khoản đã bật xác thực hai bước (TOTP) thì {@code accessToken/refreshToken} = null,
     * {@code mfaRequired} = true và {@code mfaToken} là mã tạm để gọi {@code POST /auth/mfa/verify}. Trường nào null thì
     * không xuất hiện trong JSON nên client cũ không bị đổi hình dạng phản hồi.
     */
    @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
    public record TokenRes(
            String accessToken,
            String refreshToken,
            Boolean mfaRequired,
            String mfaToken
    ) {
        public TokenRes(String accessToken, String refreshToken) {
            this(accessToken, refreshToken, null, null);
        }

        public static TokenRes mfaChallenge(String mfaToken) {
            return new TokenRes(null, null, true, mfaToken);
        }
    }

    public record MfaStatusRes(boolean enabled, boolean eligible, int recoveryCodesLeft) {}

    public record MfaSetupRes(String secret, String otpauthUri) {}

    public record MfaRecoveryRes(java.util.List<String> recoveryCodes) {}
    
    public record MessageRes(
            String message
    ) {}

    /** Link reset mật khẩu Admin tự gửi thủ công cho user khi email/OTP không nhận được. */
    public record ResetLinkRes(
            String resetLink,
            java.time.LocalDateTime expiresAt
    ) {}
}
