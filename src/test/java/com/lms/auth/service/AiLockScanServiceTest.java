package com.lms.auth.service;

import com.lms.auth.repository.UserRepository;
import com.lms.common.repository.AiUsageLogRepository;
import com.lms.common.service.NotificationService;
import java.util.Arrays;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class AiLockScanServiceTest {

    @Mock private AiUsageLogRepository aiUsageLogRepository;
    @Mock private UserRepository userRepository;
    @Mock private NotificationService notificationService;
    @InjectMocks private AiLockScanService service;

    /** Lời gọi AI không gắn người dùng từng làm cả lượt quét ném lỗi (xác nhận trên máy chủ 02/12/2026). */
    @Test
    void scan_skipsUsageRowsWithoutUser() {
        when(aiUsageLogRepository.findDistinctActiveUserIdsSince(any())).thenReturn(Arrays.asList((Long) null, 5L));
        when(userRepository.findById(5L)).thenReturn(Optional.empty());

        assertThat(service.scan()).isZero();

        verify(userRepository, never()).findById(isNull());
        verify(userRepository).findById(5L);
    }
}
