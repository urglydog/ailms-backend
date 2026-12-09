package com.lms.auth.controller;

import com.lms.auth.dto.AuthRequestDto.MfaCodeReq;
import com.lms.auth.dto.AuthResponseDto.MessageRes;
import com.lms.auth.dto.AuthResponseDto.MfaRecoveryRes;
import com.lms.auth.dto.AuthResponseDto.MfaSetupRes;
import com.lms.auth.dto.AuthResponseDto.MfaStatusRes;
import com.lms.auth.service.MfaService;
import jakarta.validation.Valid;
import java.security.Principal;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * Quản lý xác thực hai bước (TOTP) của chính người dùng đang đăng nhập. Nằm ngoài {@code /api/v1/auth/**} (đường dẫn công
 * khai) để luôn đòi JWT.
 */
@RestController
@RequestMapping("/api/v1/account/mfa")
@RequiredArgsConstructor
@PreAuthorize("isAuthenticated()")
public class AccountMfaController {

    private final MfaService mfaService;

    @GetMapping
    public MfaStatusRes status(Principal principal) {
        MfaService.Status s = mfaService.status(principal.getName());
        return new MfaStatusRes(s.enabled(), s.eligible(), s.recoveryCodesLeft());
    }

    @PostMapping("/setup")
    public MfaSetupRes setup(Principal principal) {
        MfaService.Setup s = mfaService.startSetup(principal.getName());
        return new MfaSetupRes(s.secret(), s.otpauthUri());
    }

    @PostMapping("/enable")
    public MfaRecoveryRes enable(Principal principal, @Valid @RequestBody MfaCodeReq req) {
        return new MfaRecoveryRes(mfaService.enable(principal.getName(), req.code()));
    }

    @PostMapping("/disable")
    @ResponseStatus(HttpStatus.OK)
    public MessageRes disable(Principal principal, @Valid @RequestBody MfaCodeReq req) {
        mfaService.disable(principal.getName(), req.code());
        return new MessageRes("Đã tắt xác thực hai bước cho tài khoản của bạn.");
    }
}
