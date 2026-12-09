package com.lms.auth.dto;

import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

public class AuthRequestDto {

    public record RegisterReq(
            @NotBlank(message = "Email không được để trống")
            @Email(message = "Email không hợp lệ")
            String email,

            @NotBlank(message = "Mật khẩu không được để trống")
            @Size(min = 6, message = "Mật khẩu phải từ 6 ký tự trở lên")
            String password,

            @NotBlank(message = "Họ và tên không được để trống")
            String fullName
    ) {}

    public record LoginReq(
            @NotBlank(message = "Email không được để trống")
            @Email(message = "Email không hợp lệ")
            String email,

            @NotBlank(message = "Mật khẩu không được để trống")
            String password
    ) {}

    public record MfaVerifyReq(
            @NotBlank(message = "Phiên xác thực không được để trống")
            String mfaToken,

            @NotBlank(message = "Mã xác thực không được để trống")
            @Size(max = 32, message = "Mã xác thực quá dài")
            String code
    ) {}

    public record MfaCodeReq(
            @NotBlank(message = "Mã xác thực không được để trống")
            @Size(max = 32, message = "Mã xác thực quá dài")
            String code
    ) {}

    public record VerifyOtpReq(
            @NotBlank(message = "Email không được để trống")
            @Email(message = "Email không hợp lệ")
            String email,

            @NotBlank(message = "OTP không được để trống")
            String otp
    ) {}

    public record RefreshTokenReq(
            @NotBlank(message = "Refresh Token không được để trống")
            String refreshToken
    ) {}

    public record ForgotPasswordReq(
            @NotBlank(message = "Email không được để trống")
            @Email(message = "Email không hợp lệ")
            String email
    ) {}

    public record ResetPasswordReq(
            @NotBlank(message = "Email không được để trống")
            @Email(message = "Email không hợp lệ")
            String email,

            @NotBlank(message = "OTP không được để trống")
            String otp,

            @NotBlank(message = "Mật khẩu không được để trống")
            @Size(min = 8, message = "Mật khẩu phải ≥ 8 ký tự")
            String newPassword
    ) {}

    /** Consume link reset do Admin gửi thủ công (xem {@code AdminController.sendResetLink}). */
    public record ResetPasswordByTokenReq(
            @NotBlank(message = "Token không được để trống")
            String token,

            @NotBlank(message = "Mật khẩu không được để trống")
            @Size(min = 8, message = "Mật khẩu phải ≥ 8 ký tự")
            String newPassword
    ) {}

    public record ChangePasswordReq(
            @NotBlank(message = "Mật khẩu hiện tại không được để trống")
            String currentPassword,

            @NotBlank(message = "Mật khẩu mới không được để trống")
            @Size(min = 8, message = "Mật khẩu phải ≥ 8 ký tự")
            String newPassword
    ) {}

    public record GoogleOAuthCallbackReq(
            @NotBlank(message = "Google ID Token không được để trống")
            String idToken
    ) {}

    /** Luồng mobile: app đổi mã dùng-1-lần (từ bước redirect `/oauth/google/mobile-callback`) lấy JWT thật. */
    public record GoogleMobileExchangeReq(
            @NotBlank(message = "Mã xác thực không được để trống")
            String code
    ) {}
}
